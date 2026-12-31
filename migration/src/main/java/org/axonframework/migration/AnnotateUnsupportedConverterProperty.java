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

package org.axonframework.migration;

import org.jspecify.annotations.Nullable;
import org.openrewrite.Cursor;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.Tree;
import org.openrewrite.TreeVisitor;
import org.openrewrite.marker.Markers;
import org.openrewrite.properties.PropertiesIsoVisitor;
import org.openrewrite.properties.tree.Properties;
import org.openrewrite.yaml.YamlIsoVisitor;
import org.openrewrite.yaml.tree.Yaml;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Spring-Boot-only advisory recipe for the AF4 to AF5 {@code axon.serializer.*} to {@code axon.converter.*} migration.
 * <p>
 * AF4 accepted {@code xstream} and {@code java} as values for {@code axon.serializer.general}, {@code .messages}, and
 * {@code .events}, whereas AF5's {@code ConverterProperties.ConverterType} only accepts {@code avro}, {@code cbor},
 * {@code jackson}, {@code jackson2}, and {@code default}. The rename recipe leaves unsupported values unchanged on
 * purpose so startup fails until a developer chooses a converter.
 * <p>
 * This recipe inserts a {@code # TODO(axon4to5):} comment directly above any {@code axon.converter.general},
 * {@code .messages}, or {@code .events} entry whose value is {@code xstream} or {@code java} (case-insensitive) in
 * {@code application.properties} / {@code application.yml}. The value itself is never modified. The recipe is
 * idempotent: entries already preceded by the marker comment are skipped.
 *
 * @author Vinayak Gote
 * @since 5.5.0
 */
public class AnnotateUnsupportedConverterProperty extends Recipe {

    private static final String COMMENT_MARKER =
            "TODO(axon4to5): axon.converter does not support xstream or java";
    private static final String COMMENT_MESSAGE = COMMENT_MARKER
            + "; choose avro, cbor, jackson, jackson2, or default."
            + " Stored Sagas and scheduled deadlines and events written with XStream"
            + " are read through an XStreamConverter on the legacy components, not this property.";
    private static final String COMMENT_LINE = "# " + COMMENT_MESSAGE;

    private static final Set<String> PROPERTY_KEYS = Set.of(
            "axon.converter.general",
            "axon.converter.messages",
            "axon.converter.events"
    );

    private static final Set<String> UNSUPPORTED_VALUES = Set.of("xstream", "java");

    @Override
    public String getDisplayName() {
        return "Annotate unsupported `axon.converter.*` property values";
    }

    @Override
    public String getDescription() {
        return "Inserts a one-line `# TODO(axon4to5): ...` comment above any `axon.converter.general`, "
                + "`axon.converter.messages`, or `axon.converter.events` entry whose value is `xstream` or `java` "
                + "in `application.properties` / `application.yml`. The comment lists the supported converter types "
                + "and points to `XStreamConverter` on the legacy components for stored XStream data. The value is "
                + "left untouched. Idempotent.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new TreeVisitor<Tree, ExecutionContext>() {
            @Override
            public @Nullable Tree visit(@Nullable Tree tree, ExecutionContext ctx) {
                if (tree instanceof Properties.File) {
                    return new PropertiesEntryVisitor().visit(tree, ctx);
                }
                if (tree instanceof Yaml.Documents) {
                    return new YamlEntryVisitor().visit(tree, ctx);
                }
                return tree;
            }
        };
    }

    private static boolean isUnsupportedValue(@Nullable String value) {
        return value != null && UNSUPPORTED_VALUES.contains(value.trim().toLowerCase(Locale.ROOT));
    }

    private static class PropertiesEntryVisitor extends PropertiesIsoVisitor<ExecutionContext> {

        @Override
        public Properties.File visitFile(Properties.File file, ExecutionContext ctx) {
            Properties.File f = super.visitFile(file, ctx);
            List<Properties.Content> source = f.getContent();
            List<Properties.Content> rebuilt = null;
            for (int i = 0; i < source.size(); i++) {
                Properties.Content c = source.get(i);
                boolean needsMarker = c instanceof Properties.Entry entry
                        && PROPERTY_KEYS.contains(entry.getKey())
                        && isUnsupportedValue(entry.getValue().getText())
                        && !precededByMarkerComment(source, i);
                if (needsMarker) {
                    if (rebuilt == null) {
                        rebuilt = new ArrayList<>(source.subList(0, i));
                    }
                    // The comment takes the entry's leading whitespace so it lands where the entry started,
                    // and the entry drops to the next line.
                    rebuilt.add(buildMarkerComment(c.getPrefix()));
                    rebuilt.add(((Properties.Entry) c).withPrefix("\n"));
                } else if (rebuilt != null) {
                    rebuilt.add(c);
                }
            }
            return rebuilt == null ? f : f.withContent(rebuilt);
        }

        private boolean precededByMarkerComment(List<Properties.Content> content, int entryIndex) {
            if (entryIndex == 0) {
                return false;
            }
            Properties.Content previous = content.get(entryIndex - 1);
            return previous instanceof Properties.Comment comment
                    && comment.getMessage().contains(COMMENT_MARKER);
        }

        private Properties.Comment buildMarkerComment(String entryPrefix) {
            return new Properties.Comment(
                    Tree.randomId(),
                    entryPrefix,
                    Markers.EMPTY,
                    Properties.Comment.Delimiter.HASH_TAG,
                    " " + COMMENT_MESSAGE
            );
        }
    }

    private static class YamlEntryVisitor extends YamlIsoVisitor<ExecutionContext> {

        @Override
        public Yaml.Mapping.Entry visitMappingEntry(Yaml.Mapping.Entry entry, ExecutionContext ctx) {
            Yaml.Mapping.Entry e = super.visitMappingEntry(entry, ctx);
            if (!(e.getValue() instanceof Yaml.Scalar scalar) || !isUnsupportedValue(scalar.getValue())) {
                return e;
            }
            String fullKey = resolvePropertyKey(getCursor(), e);
            if (fullKey == null || !PROPERTY_KEYS.contains(fullKey)) {
                return e;
            }
            if (hasMarkerComment(getCursor(), e)) {
                return e;
            }
            return e.withPrefix(prependComment(e.getPrefix()));
        }

        private boolean hasMarkerComment(Cursor cursor, Yaml.Mapping.Entry entry) {
            if (entry.getPrefix().contains(COMMENT_MARKER)) {
                return true;
            }
            if (!entry.getPrefix().isEmpty()) {
                return false;
            }
            // OpenRewrite attaches a leading comment on line 1 to the enclosing mapping or document prefix.
            Object current = cursor.getValue();
            Cursor c = cursor.getParent();
            while (c != null) {
                Object value = c.getValue();
                if (value instanceof Yaml.Mapping mapping) {
                    if (mapping.getEntries().isEmpty() || mapping.getEntries().get(0) != current) {
                        return false;
                    }
                    if (mapping.getPrefix().contains(COMMENT_MARKER)) {
                        return true;
                    }
                } else if (value instanceof Yaml.Document document) {
                    return document.getPrefix().contains(COMMENT_MARKER);
                } else {
                    return false;
                }
                c = c.getParent();
            }
            return false;
        }

        private @Nullable String resolvePropertyKey(Cursor cursor, Yaml.Mapping.Entry entry) {
            Deque<String> segments = new ArrayDeque<>();
            segments.addFirst(entry.getKey().getValue());
            Cursor c = cursor.getParent();
            while (c != null) {
                if (c.getValue() instanceof Yaml.Sequence) {
                    return null;
                }
                if (c.getValue() instanceof Yaml.Mapping.Entry parent) {
                    segments.addFirst(parent.getKey().getValue());
                }
                c = c.getParent();
            }
            return String.join(".", segments);
        }
    }

    private static String prependComment(String existingPrefix) {
        int lastNewline = existingPrefix.lastIndexOf('\n');
        String indent = lastNewline >= 0 ? existingPrefix.substring(lastNewline + 1) : "";
        String leading = lastNewline >= 0 ? existingPrefix.substring(0, lastNewline + 1) : "";
        return leading + indent + COMMENT_LINE + "\n" + indent;
    }
}
