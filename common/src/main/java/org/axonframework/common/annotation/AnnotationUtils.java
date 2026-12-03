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

package org.axonframework.common.annotation;

import org.jspecify.annotations.Nullable;
import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.ReflectionUtils;

import java.lang.annotation.Annotation;
import java.lang.annotation.Repeatable;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Utility class for locating annotation and attribute values on elements.
 *
 * @author Allard Buijze
 * @since 3.0
 */
public final class AnnotationUtils {

    /**
     * Boolean specifying that a {@link #findAnnotationAttributes(AnnotatedElement, String, boolean)} invocation should
     * only contain the exact attributes of the target annotation, overridden by identical attributes on meta-annotated
     * annotations.
     */
    public static final boolean OVERRIDE_ONLY = true;
    /**
     * Boolean specifying that a {@link #findAnnotationAttributes(AnnotatedElement, String, boolean)} invocation should
     * contain all attributes of the target annotation recursively taken into account attributes of other annotations
     * the target is present on.
     */
    public static final boolean ADD_ALL = false;

    /**
     * Indicates whether an annotation of given {@code annotationType} is present on the given {@code element},
     * considering that the given {@code annotationType} may be present as a meta annotation on any other annotation on
     * that element.
     *
     * @param element        The element to inspect
     * @param annotationType The type of annotation to find
     * @return {@code true} if such annotation is present.
     */
    public static boolean isAnnotationPresent(AnnotatedElement element, Class<? extends Annotation> annotationType) {
        return isAnnotationPresent(element, annotationType.getName());
    }

    /**
     * Indicates whether an annotation with given {@code annotationType} is present on the given {@code element},
     * considering that the given {@code annotationType} may be present as a meta annotation on any other annotation on
     * that element.
     *
     * @param element        The element to inspect
     * @param annotationType The name of the annotation to find
     * @return {@code true} if such annotation is present.
     */
    public static boolean isAnnotationPresent(AnnotatedElement element, String annotationType) {
        return findAnnotationAttributes(element, annotationType).isPresent();
    }

    /**
     * Find the attributes of an annotation of type {@code annotationType} on the given {@code element}. The returned
     * optional has a value present if the annotation has been found, either directly on the {@code element}, or as a
     * meta-annotation. Annotations grouped in the container annotation of a {@link Repeatable} annotation type are
     * inspected as if they were placed directly, on the {@code element} as well as on meta-annotations. When the
     * annotation is placed on the {@code element} more than once, the attributes of the first one are returned. When it
     * is found through several meta-annotations instead, their attributes are merged into one map in declaration
     * order, so a later occurrence overwrites same-named attributes of an earlier one. Use
     * {@link #findAllAnnotationAttributes(AnnotatedElement, Class)} to get the attributes of each occurrence.
     * <p>
     * The map of attributes contains all the attributes found on the annotation, as well as attributes of any
     * annotations on which the targeted annotation was placed (directly, or indirectly).
     * <p>
     * Note that the {@code value} property of annotations is reported as the simple class name (lowercase first
     * character) of the annotation. This allows specific attribute overrides for annotations that have multiple
     * meta-annotation with the {@code value} property.
     *
     * @param element        The element for find the annotation on
     * @param annotationType The type of the annotation to find
     * @return an optional that resolved to a map with attribute names and value, if the annotation is found
     */
    public static Optional<Map<String, Object>> findAnnotationAttributes(AnnotatedElement element,
                                                                         Class<? extends Annotation> annotationType) {
        return findAnnotationAttributes(element, annotationType, ADD_ALL);
    }

    /**
     * Find the attributes of an annotation of type {@code annotationType} on the given {@code element}. The returned
     * optional has a value present if the annotation has been found, either directly on the {@code element}, or as a
     * meta-annotation. Annotations grouped in the container annotation of a {@link Repeatable} annotation type are
     * inspected as if they were placed directly, on the {@code element} as well as on meta-annotations. When the
     * annotation is placed on the {@code element} more than once, the attributes of the first one are returned. When it
     * is found through several meta-annotations instead, their attributes are merged into one map in declaration
     * order, so a later occurrence overwrites same-named attributes of an earlier one. Use
     * {@link #findAllAnnotationAttributes(AnnotatedElement, Class)} to get the attributes of each occurrence.
     * <p>
     * The map of attributes contains all the attributes found on the annotation. The {@code overrideOnly} parameter
     * defines whether all attributes of any annotation on which the targeted annotation was placed (directly, or
     * indirectly) should be included. For {@link #OVERRIDE_ONLY}, only attribute overrides will be added on top of
     * that, whereas for {@link #ADD_ALL} all attributes on any meta-annotated level will be included in the result.
     * <p>
     * Note that the {@code value} property of annotations is reported as the simple class name (lowercase first
     * character) of the annotation. This allows specific attribute overrides for annotations that have multiple
     * meta-annotation with the {@code value} property.
     *
     * @param element        the element for find the annotation on
     * @param annotationType the type of the annotation to find
     * @param overrideOnly   {@code boolean} defining whether or not to only take attribute overrides from
     *                       meta-annotations into account for the result or to include all attributes from every level
     * @return an optional that resolved to a map with attribute names and value, if the annotation is found
     */
    public static Optional<Map<String, Object>> findAnnotationAttributes(AnnotatedElement element,
                                                                         Class<? extends Annotation> annotationType,
                                                                         boolean overrideOnly) {
        return findAnnotationAttributes(element, annotationType.getName(), overrideOnly);
    }

    /**
     * Find the attributes of an annotation with given {@code annotationName} on the given {@code element}. The returned
     * optional has a value present if the annotation has been found, either directly on the {@code element}, or as a
     * meta-annotation. Annotations grouped in the container annotation of a {@link Repeatable} annotation type are
     * inspected as if they were placed directly, on the {@code element} as well as on meta-annotations. When the
     * annotation is placed on the {@code element} more than once, the attributes of the first one are returned. When it
     * is found through several meta-annotations instead, their attributes are merged into one map in declaration
     * order, so a later occurrence overwrites same-named attributes of an earlier one. Use
     * {@link #findAllAnnotationAttributes(AnnotatedElement, Class)} to get the attributes of each occurrence.
     * <p>
     * The map of attributes contains all the attributes found on the annotation, as well as attributes of any
     * annotations on which the targeted annotation was placed (directly, or indirectly).
     *
     * @param element        The element for find the annotation on
     * @param annotationName The name of the annotation to find
     * @return an optional that resolved to a map with attribute names and value, if the annotation is found
     */
    public static Optional<Map<String, Object>> findAnnotationAttributes(AnnotatedElement element,
                                                                         String annotationName) {
        return findAnnotationAttributes(element, annotationName, ADD_ALL);
    }

    /**
     * Find the attributes of an annotation with given {@code annotationName} on the given {@code element}. The returned
     * optional has a value present if the annotation has been found, either directly on the {@code element}, or as a
     * meta-annotation. Annotations grouped in the container annotation of a {@link Repeatable} annotation type are
     * inspected as if they were placed directly, on the {@code element} as well as on meta-annotations. When the
     * annotation is placed on the {@code element} more than once, the attributes of the first one are returned. When it
     * is found through several meta-annotations instead, their attributes are merged into one map in declaration
     * order, so a later occurrence overwrites same-named attributes of an earlier one. Use
     * {@link #findAllAnnotationAttributes(AnnotatedElement, Class)} to get the attributes of each occurrence.
     * <p>
     * The map of attributes contains all the attributes found on the annotation. The {@code overrideOnly} parameter
     * defines whether all attributes of any annotation on which the targeted annotation was placed (directly, or
     * indirectly) should be included. For {@link #OVERRIDE_ONLY}, only attribute overrides will be added on top of
     * that, whereas for {@link #ADD_ALL} all attributes on any meta-annotated level will be included in the result.
     * <p>
     * Note that the {@code value} property of annotations is reported as the simple class name (lowercase first
     * character) of the annotation. This allows specific attribute overrides for annotations that have multiple
     * meta-annotation with the {@code value} property.
     *
     * @param element        the element for find the annotation on
     * @param annotationName the name of the annotation to find
     * @param overrideOnly   {@code boolean} defining whether or not to only take attribute overrides from
     *                       meta-annotations into account for the result or to include all attributes from every level
     * @return an optional that resolved to a map with attribute names and value, if the annotation is found
     */
    public static Optional<Map<String, Object>> findAnnotationAttributes(AnnotatedElement element,
                                                                         String annotationName,
                                                                         boolean overrideOnly) {
        Map<String, Object> attributes = new HashMap<>();
        Annotation ann = getAnnotation(element, annotationName);
        boolean found = false;
        if (ann != null) {
            collectAttributes(ann, attributes);
            found = true;
        } else {
            HashSet<String> visited = new HashSet<>();
            for (Annotation metaAnn : annotationsOf(element)) {
                if (collectAnnotationAttributes(metaAnn.annotationType(),
                                                annotationName,
                                                visited,
                                                attributes,
                                                overrideOnly)) {
                    found = true;
                    collectAttributes(metaAnn, attributes, overrideOnly);
                }
            }
        }
        return found ? Optional.of(attributes) : Optional.empty();
    }

    /**
     * Find the {@code attributeName} of an annotation of type {@code annotationType} on the given {@code element}. The
     * returned optional has a value present if the annotation has been found, either directly on the {@code element},
     * or as a meta-annotation, <em>if</em> the named attribute exist.
     *
     * @param element        the element to find the annotation on
     * @param annotationType the type of the annotation to find
     * @param attributeName  the name of the attribute to find
     * @return an optional that resolved to the attribute value, if the annotation is found and if the attribute exists
     */
    @SuppressWarnings("unchecked")
    public static <T> Optional<T> findAnnotationAttribute(AnnotatedElement element,
                                                          Class<? extends Annotation> annotationType,
                                                          String attributeName) {
        return findAnnotationAttributes(element, annotationType.getName())
                .map(attributes -> attributes.get(attributeName))
                .map(attribute -> (T) attribute);
    }

    /**
     * Find the attributes of every occurrence of an annotation of type {@code annotationType} on the given
     * {@code element}. Each entry in the returned {@link List} represents a single occurrence of the annotation, found
     * either directly on the {@code element}, or as a meta-annotation on any level of the annotations present on the
     * {@code element}.
     * <p>
     * In contrast to {@link #findAnnotationAttributes(AnnotatedElement, Class, boolean)}, this method does not stop at
     * the first occurrence. All direct and meta-annotated occurrences are reported. When the {@code annotationType} is
     * {@link Repeatable}, occurrences grouped in its {@link Repeatable#value() container annotation} are reported as
     * separate entries as well, on any level. Likewise, every annotation grouped in the container annotation of any
     * other {@link Repeatable} annotation type is inspected as a separate meta-annotation.
     * <p>
     * On every level, annotations are retrieved following the semantics of
     * {@link AnnotatedElement#getAnnotationsByType(Class)}. As such, for a {@link Class}, annotations of a type that is
     * {@link java.lang.annotation.Inherited} are only taken from a superclass when the class itself does not declare
     * any annotation of that type, either directly or grouped in its container annotation.
     * <p>
     * The map of attributes of an occurrence contains the attributes of the given {@code annotationType}. Their values
     * are overridden by same-named attributes of the annotations through which the occurrence was meta-annotated, with
     * attributes of annotations closer to the {@code element} taking precedence. Other attributes of those annotations
     * are not included.
     * <p>
     * Note that the {@code value} property of annotations is reported as the simple class name (lowercase first
     * character) of the annotation. This allows specific attribute overrides for annotations that have multiple
     * meta-annotations with the {@code value} property.
     *
     * @param element        the element to find the annotation occurrences on
     * @param annotationType the type of the annotation to find
     * @return a list containing a map with attribute names and values per found occurrence of the annotation, or an
     * empty list if the annotation is not found
     * @since 5.5.0
     */
    public static List<Map<String, Object>> findAllAnnotationAttributes(AnnotatedElement element,
                                                                        Class<? extends Annotation> annotationType) {
        Repeatable repeatable = annotationType.getAnnotation(Repeatable.class);
        Class<? extends Annotation> containerType = repeatable != null ? repeatable.value() : null;
        List<Map<String, Object>> occurrences = new ArrayList<>();
        collectAllAnnotationAttributes(element, annotationType, containerType, new HashSet<>(), occurrences);
        return occurrences;
    }

    private static void collectAllAnnotationAttributes(AnnotatedElement element,
                                                       Class<? extends Annotation> annotationType,
                                                       @Nullable Class<? extends Annotation> containerType,
                                                       Set<Class<? extends Annotation>> path,
                                                       List<Map<String, Object>> occurrences) {
        // Covers both directly present occurrences and those grouped in the repeatable container annotation
        for (Annotation annotation : element.getAnnotationsByType(annotationType)) {
            Map<String, Object> attributes = new HashMap<>();
            collectAttributes(annotation, attributes);
            occurrences.add(attributes);
        }
        // Annotations of a repeatable type, both directly present and grouped in their container, are inspected once
        Set<Class<? extends Annotation>> inspectedTypes = new HashSet<>();
        for (Annotation annotation : element.getAnnotations()) {
            Class<? extends Annotation> type = annotation.annotationType();
            if (type.equals(annotationType) || type.equals(containerType)) {
                continue;
            }
            Class<? extends Annotation> repeatedType = repeatedTypeOf(type);
            Class<? extends Annotation> inspectedType = repeatedType != null ? repeatedType : type;
            if (inspectedTypes.add(inspectedType)) {
                for (Annotation metaAnnotation : element.getAnnotationsByType(inspectedType)) {
                    collectMetaAnnotatedOccurrences(metaAnnotation, annotationType, containerType, path, occurrences);
                }
            }
        }
    }

    private static void collectMetaAnnotatedOccurrences(Annotation metaAnnotation,
                                                        Class<? extends Annotation> annotationType,
                                                        @Nullable Class<? extends Annotation> containerType,
                                                        Set<Class<? extends Annotation>> path,
                                                        List<Map<String, Object>> occurrences) {
        Class<? extends Annotation> type = metaAnnotation.annotationType();
        if (!path.add(type)) {
            return;
        }
        List<Map<String, Object>> metaOccurrences = new ArrayList<>();
        collectAllAnnotationAttributes(type, annotationType, containerType, path, metaOccurrences);
        path.remove(type);
        for (Map<String, Object> metaOccurrence : metaOccurrences) {
            collectAttributes(metaAnnotation, metaOccurrence, OVERRIDE_ONLY);
            occurrences.add(metaOccurrence);
        }
    }

    /**
     * Returns the {@link Repeatable} annotation type of which the given {@code type} is the container annotation, or
     * {@code null} if the given {@code type} is not a container annotation.
     * <p>
     * A type is a container annotation when its {@code value} attribute is an array of an annotation type that declares
     * the given {@code type} as its {@link Repeatable#value() container}.
     *
     * @param type the annotation type to inspect
     * @return the annotation type repeated through the given container {@code type}, or {@code null} if the given
     * {@code type} is not a container annotation
     * @since 5.5.0
     */
    public static @Nullable Class<? extends Annotation> repeatedTypeOf(Class<? extends Annotation> type) {
        Method valueMethod;
        try {
            valueMethod = type.getDeclaredMethod("value");
        } catch (NoSuchMethodException e) {
            return null;
        }
        Class<?> componentType = valueMethod.getReturnType().getComponentType();
        if (componentType == null || !componentType.isAnnotation()) {
            return null;
        }
        Repeatable repeatable = componentType.getAnnotation(Repeatable.class);
        if (repeatable == null || !repeatable.value().equals(type)) {
            return null;
        }
        //noinspection unchecked
        return (Class<? extends Annotation>) componentType;
    }

    /**
     * Find the attributes of an annotation of type {@code annotationType} on the given {@code type}, following a
     * layered search strategy. The search stops as soon as the {@code expectedAttributes} predicate returns
     * {@code true} for the found attributes.
     * <p>
     * The search follows this ordering:
     * <ol>
     *     <li>The {@code type} itself</li>
     *     <li>The {@link Class#getEnclosingClass() enclosing classes} (from innermost to outermost) of the {@code type}</li>
     *     <li>The {@link Class#getPackage() package} of the {@code type}</li>
     *     <li>The {@link Class#getModule() module} of the {@code type}</li>
     * </ol>
     *
     * @param type               the type to search for the annotation on taking the described ordering
     * @param annotationType     the type of the annotation to find
     * @param expectedAttributes a predicate that returns {@code true} when the desired attribute is found in the
     *                           attributes map, indicating the search should stop. For example, to search until a
     *                           non-empty "namespace" attribute is found:
     *                           {@code attrs -> !StringUtils.emptyOrNull((String) attrs.get("namespace"))}
     * @return an optional containing the attributes map if the annotation was found and the predicate was satisfied,
     * or an empty optional if the annotation was not found at any level
     */
    public static Optional<Map<String, Object>> findAnnotationAttributesOnType(
            Class<?> type,
            Class<? extends Annotation> annotationType,
            Predicate<Map<String, Object>> expectedAttributes
    ) {
        // Look at the type itself
        Optional<Map<String, Object>> attributes =
                findAnnotationAttributes(type, annotationType).filter(expectedAttributes);
        if (attributes.isPresent()) {
            return attributes;
        }

        // Look at enclosing classes
        for (Class<?> enclosingClass : ReflectionUtils.enclosingClassesOf(type)) {
            attributes = findAnnotationAttributes(enclosingClass, annotationType).filter(expectedAttributes);
            if (attributes.isPresent()) {
                return attributes;
            }
        }

        // Look at the package
        attributes = findAnnotationAttributes(type.getPackage(), annotationType).filter(expectedAttributes);
        if (attributes.isPresent()) {
            return attributes;
        }

        // Look at the module
        return findAnnotationAttributes(type.getModule(), annotationType).filter(expectedAttributes);
    }

    private static boolean collectAnnotationAttributes(Class<? extends Annotation> target,
                                                       String annotationType,
                                                       Set<String> visited,
                                                       Map<String, Object> attributes,
                                                       boolean overrideOnly) {
        Annotation ann = getAnnotation(target, annotationType);
        if (ann != null) {
            collectAttributes(ann, attributes);
            return true;
        }

        if (!visited.add(target.getName())) {
            return false;
        }

        for (Annotation metaAnn : annotationsOf(target)) {
            if (collectAnnotationAttributes(metaAnn.annotationType(),
                                            annotationType,
                                            visited,
                                            attributes,
                                            overrideOnly)) {
                collectAttributes(metaAnn, attributes, overrideOnly);
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the annotations present on the given {@code element}, including the annotations grouped in a container
     * annotation of a {@link Repeatable} annotation type. The repeated annotations directly follow their container
     * annotation, allowing the meta-annotation lookups to inspect each of them as if it were placed on the
     * {@code element} directly. A repeatable annotation placed directly on the {@code element} next to its container
     * annotation is included once.
     */
    private static List<Annotation> annotationsOf(AnnotatedElement element) {
        Annotation[] annotations = element.getAnnotations();
        List<Annotation> result = new ArrayList<>(annotations.length);
        Set<Class<? extends Annotation>> expandedTypes = new HashSet<>();
        for (Annotation annotation : annotations) {
            Class<? extends Annotation> repeatedType = repeatedTypeOf(annotation.annotationType());
            if (repeatedType != null) {
                result.add(annotation);
                if (expandedTypes.add(repeatedType)) {
                    result.addAll(List.of(element.getAnnotationsByType(repeatedType)));
                }
            } else if (!expandedTypes.contains(annotation.annotationType())) {
                result.add(annotation);
            }
        }
        return result;
    }

    /**
     * Returns the attributes of the given {@code annotation}, keyed by attribute name.
     * <p>
     * Note that the {@code value} property of the annotation is reported as the simple class name (lowercase first
     * character) of the annotation, consistent with
     * {@link #findAnnotationAttributes(AnnotatedElement, Class) findAnnotationAttributes(...)}.
     *
     * @param annotation the annotation to read the attributes of
     * @return a map with the attribute names and values of the given {@code annotation}
     * @since 5.5.0
     */
    public static Map<String, Object> attributesOf(Annotation annotation) {
        Map<String, Object> attributes = new HashMap<>();
        collectAttributes(annotation, attributes);
        return attributes;
    }

    private @Nullable static Annotation getAnnotation(AnnotatedElement target, String annotationType) {
        for (Annotation annotation : annotationsOf(target)) {
            if (annotationType.equals(annotation.annotationType().getName())) {
                return annotation;
            }
        }
        return null;
    }

    private static <T extends Annotation> void collectAttributes(T ann, Map<String, Object> attributes) {
        collectAttributes(ann, attributes, ADD_ALL);
    }

    private static <T extends Annotation> void collectAttributes(T ann,
                                                                 Map<String, Object> attributes,
                                                                 boolean overrideOnly) {
        Method[] methods = ann.annotationType().getDeclaredMethods();
        for (Method method : methods) {
            if (method.getParameterCount() == 0 && method.getReturnType() != void.class) {
                try {
                    String key = resolveName(method);
                    if (!method.canAccess(ann)) {
                        // Allows reading attributes of non-public annotations
                        method.trySetAccessible();
                    }
                    Object value = method.invoke(ann);
                    if (overrideOnly) {
                        attributes.computeIfPresent(key, (k, v) -> value);
                    } else {
                        attributes.put(key, value);
                    }
                } catch (IllegalAccessException | InvocationTargetException e) {
                    throw new AxonConfigurationException("Error while inspecting annotation values", e);
                }
            }
        }
    }

    private static String resolveName(Method method) {
        if ("value".equals(method.getName())) {
            String simpleName = method.getDeclaringClass().getSimpleName();
            return simpleName.substring(0, 1).toLowerCase(Locale.ENGLISH).concat(simpleName.substring(1));
        }
        return method.getName();
    }

    /**
     * Validate whether the given {@code target} annotation {@link Class} is meta-annotated with the given
     * {@code subject}. If this is the case for the {@code target} itself or any meta-annotation on any level of the
     * {@code target}, {@code true} will be returned. Annotations grouped in the container annotation of a
     * {@link Repeatable} annotation type are inspected as if they were placed directly.
     * <p>
     * Any {@link Annotation} classes which are directly annotated or meta-annotated with the given {@code subject} will
     * be stored in the {@code annotatedWithSubject} {@link Set}. The {@code visited} {@code Set} is used to ignore
     * annotations which have already been validated.
     *
     * @param target               the annotation {@link Class} to validate if it is annotated with the given
     *                             {@code subject}
     * @param subject              the annotation {@link Class} to check whether it is present on the given
     *                             {@code target}, directly or through meta-annotations
     * @param annotatedWithSubject a {@link Set} to store all class' in which are annotated with the {@code subject},
     *                             either directly or through meta-annotations
     * @param visited              a {@link Set} containing all annotation class' which have been visited in the process
     *                             to overcome an endless validation loop
     * @return {@code true} if the {@code target} or any meta-annotations of the {@code target} are annotated with the
     * {@code subject}, {@code false} otherwise
     */
    public static boolean isAnnotatedWith(Class<? extends Annotation> target,
                                          Class<? extends Annotation> subject,
                                          Set<Class<? extends Annotation>> annotatedWithSubject,
                                          Set<Class<? extends Annotation>> visited) {
        boolean hasSubjectAnnotation = false;
        for (Annotation metaAnnotation : annotationsOf(target)) {
            if (subject.isAssignableFrom(metaAnnotation.annotationType())) {
                annotatedWithSubject.add(target);
                hasSubjectAnnotation = true;
            }
        }

        if (visited.add(target)) {
            for (Annotation metaAnnotation : annotationsOf(target)) {
                if (isAnnotatedWith(metaAnnotation.annotationType(), subject, annotatedWithSubject, visited)) {
                    annotatedWithSubject.add(target);
                    hasSubjectAnnotation = true;
                }
            }
        }

        return hasSubjectAnnotation;
    }

    /**
     * Indicates whether an annotation whose {@link Class#getSimpleName() simple name} matches the given
     * {@code annotationName}, ignoring case, is present directly on the given {@code element}.
     * <p>
     * This is useful to detect annotations that exist in several variants across different libraries -- for
     * example, the {@code Nullable} annotations provided by jspecify, JSR-305, and Jakarta -- without requiring a
     * hard dependency on any specific one.
     * <p>
     * Annotation libraries do not always agree where an annotation belongs: jspecify's {@code Nullable} targets
     * {@code TYPE_USE}, while {@code javax.annotation.Nullable} and {@code jakarta.annotation.Nullable} land in the
     * declaration position. When {@code element} is a {@link java.lang.reflect.Parameter}, both positions are
     * checked: the parameter's own annotations, and those on
     * {@link java.lang.reflect.Parameter#getAnnotatedType()}. Callers do not need to check both themselves.
     * <p>
     * Only annotations with {@link java.lang.annotation.RetentionPolicy#RUNTIME} retention can be found. Notably,
     * {@code org.jetbrains.annotations.Nullable} uses {@link java.lang.annotation.RetentionPolicy#CLASS} retention
     * and is therefore absent from the class file at runtime, in either position. Since Kotlin compiles its nullable
     * types to exactly that annotation, a Kotlin {@code T?} cannot be recognized here either. Use a
     * {@link org.axonframework.common.nullability.NullabilityResolver} instead, which the Kotlin extension
     * implements by reading Kotlin's own metadata.
     *
     * @param element        the element to inspect
     * @param annotationName the simple name of the annotation to find, matched ignoring case
     * @return {@code true} if an annotation with the given simple name is present directly on the {@code element},
     * or, when {@code element} is a {@link java.lang.reflect.Parameter}, on its annotated type
     */
    public static boolean hasAnnotationNamed(AnnotatedElement element, String annotationName) {
        for (Annotation annotation : element.getAnnotations()) {
            if (annotation.annotationType().getSimpleName().equalsIgnoreCase(annotationName)) {
                return true;
            }
        }
        if (element instanceof Parameter parameter) {
            for (Annotation annotation : parameter.getAnnotatedType().getAnnotations()) {
                if (annotation.annotationType().getSimpleName().equalsIgnoreCase(annotationName)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Creates a {@link Predicate} that checks whether the given {@link Member} is annotated with the given
     * {@code annotationType}.
     *
     * @param annotationType The annotation type to check.
     * @return Predicate that checks whether the given annotation is present.
     */
    public static Predicate<Member> isAnnotatedWith(Class<? extends Annotation> annotationType) {
        return it -> it instanceof AnnotatedElement && isAnnotationPresent((AnnotatedElement) it, annotationType);
    }

    /**
     * Returns a predicate testing if a type of the given instance is annotated with provided annotation type.
     *
     * @param annotationType An annotated type to check for.
     * @return The predicate.
     */
    public static Predicate<Object> isTypeAnnotatedWith(Class<? extends Annotation> annotationType) {
        return instance -> isAnnotationPresent(instance.getClass(), annotationType);
    }

    /**
     * Returns a predicate testing id a type of given instance us annotated with provided annotation type having a
     * single attribute value equals to the provided one.
     *
     * @param annotationType The annotation type to check for.
     * @param attributeName  The name of the attribute.
     * @param value          The value of the attribute.
     * @return The predicate.
     */
    public static Predicate<Object> isTypeAnnotatedWithHavingAttributeValue(
            Class<? extends Annotation> annotationType,
            String attributeName,
            @Nullable Object value) {
        return instance -> findAnnotationAttributes(instance.getClass(), annotationType)
                .filter(attribute -> (value != null)
                        ? attribute.containsKey(attributeName) && value.equals(attribute.get(attributeName))
                        : attribute.containsKey(attributeName) && attribute.get(attributeName) == null
                )
                .isPresent();
    }

    private AnnotationUtils() {
        // Utility class
    }
}
