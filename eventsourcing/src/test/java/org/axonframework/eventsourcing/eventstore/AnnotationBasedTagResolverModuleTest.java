/*
 * Copyright (c) 2010-2026. Axon Framework
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.axonframework.eventsourcing.eventstore;

import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.axonframework.messaging.eventstreaming.Tag;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.module.Configuration;
import java.lang.module.ModuleFinder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Validates the behaviour of the {@link AnnotationBasedTagResolver} for a payload of a named module, which the test
 * class path cannot show.
 *
 * @author Alexey Afanasyev
 * @since 5.5.0
 */
class AnnotationBasedTagResolverModuleTest {

    private static final String MODULE = "tagged";

    @Test
    void readsMemberOfPackageThatIsNotExportedThroughItsExportedDeclaration(@TempDir Path directory)
            throws Exception {
        // given
        Path sources = directory.resolve("src");
        write(sources.resolve("module-info.java"), "module tagged { exports tagged.api; }");
        write(sources.resolve("tagged/api/Tagged.java"), """
                package tagged.api;

                import org.axonframework.eventsourcing.annotation.EventTag;

                public interface Tagged {

                    @EventTag(key = "iface")
                    String id();

                    static Tagged create() {
                        return new tagged.internal.Hidden();
                    }
                }
                """);
        write(sources.resolve("tagged/internal/Hidden.java"), """
                package tagged.internal;

                import org.axonframework.eventsourcing.annotation.EventTag;

                public class Hidden implements tagged.api.Tagged {

                    @EventTag(key = "own")
                    @Override
                    public String id() {
                        return "hidden";
                    }
                }
                """);
        Object payload = loadModule(sources, directory.resolve("classes"))
                .loadClass("tagged.api.Tagged")
                .getMethod("create")
                .invoke(null);

        // when
        var result = new AnnotationBasedTagResolver().resolve(new GenericEventMessage(new MessageType("event"),
                                                                                      payload));

        // then
        assertEquals(Set.of(new Tag("iface", "hidden"), new Tag("own", "hidden")), result);
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /**
     * Compiles the given sources into one named module that reads the unnamed module of this test, where Axon Framework
     * is, and returns the class loader of a layer that holds that module.
     */
    private ClassLoader loadModule(Path sources, Path classes) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "This test needs a JDK");
        var arguments = new ArrayList<>(List.of("-d", classes.toString(),
                                                "--add-reads", MODULE + "=ALL-UNNAMED",
                                                "--class-path", System.getProperty("java.class.path")));
        try (var files = Files.walk(sources)) {
            files.map(Path::toString).filter(file -> file.endsWith(".java")).forEach(arguments::add);
        }
        assertEquals(0, compiler.run(null, null, null, arguments.toArray(String[]::new)));

        ClassLoader testLoader = getClass().getClassLoader();
        Configuration configuration = ModuleLayer.boot().configuration()
                                                 .resolve(ModuleFinder.of(classes), ModuleFinder.of(), Set.of(MODULE));
        var controller = ModuleLayer.defineModulesWithOneLoader(configuration, List.of(ModuleLayer.boot()),
                                                                testLoader);
        Module module = controller.layer().findModule(MODULE).orElseThrow();
        controller.addReads(module, testLoader.getUnnamedModule());
        return controller.layer().findLoader(MODULE);
    }
}
