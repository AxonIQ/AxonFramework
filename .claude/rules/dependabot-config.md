# Dependabot Configuration Rules

## Rule

**Exclude modules from a Dependabot Maven entry with `exclude-paths`, never with `!` entries in `directories`.**

Dependabot's Maven updater follows the `<modules>` of the root pom (including those in the `examples` profile).
The `!` negation in `directories` only filters the list of directories to scan. It does not filter modules discovered
through that traversal. A module meant to live in its own entry therefore still falls under the root entry's `ignore`
rules.

Use repository-relative paths without `!`. The patterns are relative to the entry's `directory`:

```yaml
- package-ecosystem: maven
  directory: "/"
  exclude-paths:
    - "examples/university-java-springboot-4"
```

## Why

The root entry ignores Spring Boot 4, springdoc 3.x and Spring Cloud 2025.1+ to keep the Spring Boot 3 modules on
their supported versions. Spring Boot 4 modules that were still reached through the root entry were *downgraded*
(springdoc 3.x to 2.10.1), which broke their builds.

## Keep dependent versions together

- Spring Boot 4 modules get their own entry without the Boot 3 `ignore` rules.
- Spring Cloud train and Spring Boot must match: `2025.0.x` needs Boot 3.5, `2025.1.x` needs Boot 4.0, and
  `2026.0.x` needs Boot 4.2.x. Check this on every Dependabot PR that bumps `spring-cloud.version`.
- springdoc 2.x needs Boot 3, springdoc 3.x needs Boot 4.
- A bump that changes one of these must change the others in the same PR. Dependabot does not do this on its own.

## Verifying a Dependabot PR

Check out the PR branch in the current worktree (`gh pr checkout <n>`), never a new worktree. Run the examples build
(`./mvnw -Pexamples -Pintegration-test verify`), because CI stops at the first failing module and skips the rest.
