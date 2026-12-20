
# Gemma — repo conventions for Claude Code

Ground rules for adding features and tests in this repo. Project-specific; supplements (does not replace) the user-global `~/.claude/CLAUDE.md`.

## Build

- **JDK 25** (temurin-25, matches production Tomcat). Older JDKs fail with cryptic enforcer errors.
  ```bash
  export JAVA_HOME="/Library/Java/JavaVirtualMachines/temurin-25.jdk/Contents/Home"
  export PATH="$JAVA_HOME/bin:$PATH"
  ```
- **Full IT pass** against MySQL gemdtest:
  ```bash
  mvn -pl gemma-core verify -Dgemma.hibernate.hbm2ddl.auto=create
  ```
  The `hbm2ddl.auto=create` flag is required (`.jenkins/Jenkinsfile` passes it too): without it no schema is built and `sql/init-acls.sql` fails on `acl_entry`. The password defaults to `1234`, matching `testdb` in `docker-compose.yml`.
- **When a context fails to load**, hundreds of `ApplicationContext failure threshold (1) exceeded` errors follow. Search for the first `Failed to load ApplicationContext` / `Caused by:`.
- **gemdtest reset** happens at test startup (`CreateDatabasePopulator`). `gemmatest` needs `GRANT CREATE ON *.* TO 'gemmatest'@'localhost';` once. Fallbacks:
  - `-Dtestdb.reset -Dgemma.testdb.password=1234` cleans the schema via Flyway before Spring boots.
  - Manual, run by the user with `!` (the sandbox blocks credentialed destructive DB ops): `mysql -h 127.0.0.1 -P 3307 -ugemmatest -p1234 -e 'DROP DATABASE IF EXISTS gemdtest; CREATE DATABASE gemdtest;'`
- **Sub-agents:** `mvn -pl gemma-core compile test-compile -q` must pass. Full `mvn verify` is for orchestrator-led runs.
- **Javadoc is a CI gate that `mvn verify` does not run.** Before pushing any change to doc comments: `mvn -B -P release package -DskipTests`. Frequent hard errors: `{@link}` to an unimported type or nonexistent overload (name the owner for a collaborator's method); first heading must be `<h2>` in a class comment and `<h4>` in a method comment.
- **The Jenkins site stage is separate** (`mvn site-deploy`) and reads the javadoc config under `<reporting>` in the parent `pom.xml`. Keep it in sync with the `<build>` one, keep its pinned `<version>`, and reproduce with `mvn -B site` (full reactor, not `-N`). A resolution error there hides doclint errors behind it.
- **Module dependency versions can differ** and only `javadoc:aggregate` notices; check with `mvn dependency:tree -Dincludes=<group>:<artifact>`.

## Parallel work (multi-agent renovations)

The repo supports parallel sub-agents through git worktrees. Pattern that has been validated end-to-end:

1. Orchestrator creates a pre-baselined worktree from the main checkout:
   ```bash
   git worktree add -B <branch> .claude/worktrees/agent-<short-id> <expected-sha>
   ```
2. Sub-agent is briefed with the worktree's absolute path and an explicit "stay in this path" rule. **Agents must not `cd` into the main repo** — doing so wipes `target/` for any other parallel agent.
3. Sub-agent reports compile-clean (and optionally a focused `mvn -Dtest=...`), commits with a concise message (NO `Co-Authored-By: Claude` trailer — overridden from the global default for this repo), reports back the SHA.
4. Orchestrator merges with `--no-ff` so the integration commit is visible in `git log`.

`isolation:"worktree"` on the Agent tool is broken on this branch (branches off `development`, not current branch — and the sandbox blocks `git reset --hard` from inside the agent so an agent on the wrong baseline can't fix itself). Use the manual worktree pattern instead.

`gemdtest` is single-tenant — parallel agents that run integration tests will corrupt each other's schema. Either gate parallel agents to compile-only validation, or serialize them.

The reusable sub-agent brief skeleton lives in user memory (`feedback_agent_brief_template.md`). Use it.

## Tests

### Fast by default, slow on demand

`mvn verify` must be fast and deterministic: no real network, no binaries beyond `mysql`, no platform-specific filesystem assumptions. Default exclusion is `${excludedGroups}` = `network,slow` (parent `pom.xml`; surefire also excludes `integration`, which runs in failsafe).

- `@Tag("integration")`: failsafe only; runs in `mvn verify`.
- `@Tag("network")`: cheap external reachability probe; excluded.
- `@Tag("slow")`: heavy in-JVM work or large downloads; excluded. Run with `-DexcludedGroups=network`, or `-DexcludedGroups=` for everything. To select only slow: `-Dgroups=slow -DexcludedGroups=network`.
- `geo`, `pubmed`, `goldenPath` are descriptive only. Pair them with `slow` or `integration` at class level.

Traps: a method-level `@Tag("slow")` does not filter the class; `@NetworkAvailable` skips only when the host is unreachable, so a rejected key still fails the test.

Moving a test off the network/env path:

1. OS or binary bound: `@EnabledOnOs` or an `assumeThat(binary).exists()` guard.
2. External network: cache the payload under `src/test/resources/data/...`, load classpath first with network fallback; `@Tag("integration")` anything that still downloads.
3. Large payloads: trim with a format-aware tool (OWL with ROBOT or Protégé, never `sed`; h5ad with `anndata`; MEX by trimming `matrix.mtx` rows).
4. Heavy setup: construct directly in `@BeforeEach` if a Spring context isn't needed.
5. Concurrency race: fix it in production code and add a timing-independent guard; no `Thread.sleep`.

Keep the over-the-wire variant tagged; don't lose coverage.

### JUnit framework

- **JUnit 5 (Jupiter)**. Use the `*5` base classes: `BaseTest5`, `BaseIntegrationTest5`, `BaseSpringContextTest5`, `BaseDatabaseTest5`, `BaseCliTest5`, `AbstractGeoServiceTest5`.
- `BaseDatabaseTest5` disables L2 cache — assertions about L2-amplified cache-staleness CANNOT be reproduced through this path. Write a regression guard that pins the cross-session-reload invariants instead; the L2 amplifier is downstream.
- Network gating via `@ExtendWith(NetworkAvailableExtension.class)` + `@NetworkAvailable(url = "...")` at the class or method level.

## Performance

If something is slow, fix it; caching is not a substitute.

- Probe a running instance with `scripts/perf_search.py` (default frink; `--runs`, `--out`, `--evict`, `--only`, `--base`, `--anonymous`) after perf-touching changes. Add endpoints in its `*_cases()` builders.
- Find the time before guessing: the `CompositeSearchSource` per-source WARN log, per-phase StopWatch logs on hot endpoints (`AnnotationsWebService.getTerms`, `getExpressionLevelsDiffEx`), and DAO `Nms` warnings. Follow that pattern in new hot paths.
- Under 100 ms: don't cache. 100-500 ms: fix if clean, cache as backstop. Over 1 s: needs a structural fix.
- Cache only non-empty search results. New caches register in `EhcacheConfig#APP_CACHES` with a `CacheSpec` and are evicted through `/admin/caches`; no per-endpoint evict handlers.

## Feature workflow

- **Scope minimal.** Don't add features, refactor, or introduce abstractions beyond what the task requires. A bug fix doesn't need surrounding cleanup. Don't design for hypothetical future requirements.
- **No half-finished implementations.** If a change requires a multi-commit landing (refactor + migration + cleanup), each commit must compile and pass focused tests. The merge ordering of feature commits matters for the `git log` story.
- **Service decomposition.** Several services have been split into `*ReadService` + `*WriteService` (see `feature.gsec.absorption` chain). Tests that depend on the split need their `@TestComponent` `@Configuration` updated with the new `*ReadService` mock beans — context init fails otherwise. The template is commit `17dfbd208c`.
- **Audit migration (Phase C).** Three new annotations replace imperative `auditTrailService.addUpdateEvent(...)` calls:
  - `@Audited(value, message?, messageSpel?)` — `@AfterReturning`; fires on every successful return.
  - `@AuditedConditional(value, when=spel, ...)` — `@AfterReturning`; fires only when the SpEL predicate is true.
  - `@AuditedOnError(value, exception, messageSpel?)` — `@AfterThrowing`; fires on catch-block emission, routes through `REQUIRES_NEW` so the row survives wrapping rollback. Repeatable (`@AuditedOnErrors` container) with most-specific-instanceof dispatch.
  - The first `Auditable` argument is the target. SpEL has access to parameters by name (the `-parameters` compile flag is on project-wide), `#result`, `#exception`.
  - Aspects do NOT fire on private or self-invoked methods. To migrate such a callsite, hoist into a co-bean (`*HelperServiceImpl` precedent) and call through the bean.
  - In AOP-less test contexts (`*ServiceTest` wiring the impl directly with no proxy), `verify(auditTrailService).addUpdateEvent(...)` lines become stale after migration — drop them; aspect coverage lives in `AuditedAspectTest`.
  - Plan in `docs/audit/AUDIT_ADVICE_RETIREMENT_PLAN.md`.
- **No `Co-Authored-By: Claude`** in commit messages on this repo. Overrides global default.
- **Don't use the phrase "load-bearing"** in commit messages, comments, or memory notes — it has become a crutch. Pick a specific word.

## Pitfalls

- **No transaction may span a compute.** A transaction holds its connection until commit (`DELAYED_ACQUISITION_AND_HOLD`) and Hikari recycles at 30 minutes. Read in a short transaction, compute with none, write in a short transaction, with `@Transactional(propagation = Propagation.NEVER)` on the orchestrator. Mark computations `@LongComputation` (`TransactionSpanningComputeRuleTest` enforces it).
  - `NEVER` is viral upward: split transactional callers too.
  - A self-invocation gets no transaction; go through a `@Lazy @Autowired` interface-typed self-reference or a co-bean.
  - Don't commit a delete before the compute: `compute → (remove + persist)`, with the write step one method.
  - Entities carried between steps are detached. Test in `BaseIntegrationTest5` (not transactional), not `BaseDatabaseTest5`.
- **`AbstractAsyncFactoryBean` as a `@Bean` in a JUnit 5 Spring context** initializes before `@BeforeEach`. Construct it directly and `destroy()` it in `@AfterEach` (see `HomologeneServiceTest`).
- **Hibernate Search `directory.root`**: blank, placeholder or relative `gemma.search.dir` is coerced by `HibernateConfig.resolveSearchIndexBase`; don't bypass it.
- **Run single tests with `mvn test -Dtest=…` / `mvn verify -Dtest=…`**, never `surefire:test` directly: the Mockito agent path is resolved in `process-test-classes`, and skipping it looks like a JVM crash with `Tests run: 0`.
- **Entity `hashCode()`**: sets mix persisted and transient instances. Id-based hashes change on persist; business keys are safe only if set at construction and immutable. When in doubt `return getClass().hashCode();` with id-or-business-key `equals` (pattern: `PreboardedExperiment.Factory.newInstance`).

## Reference docs

🛑 **New recces, figures and working design docs go in the EVAL repo**
(`~/Dev/gemma-curation-agents-eval`), not here (Paul, 2026-08-28). This repo tracks code.

The existing `docs/` tree (152 docs, see `docs/INDEX.md`) stays where it is and remains the
reference for anything already written; only `README.md` and this file sit at the repo root.
Correct a doc in place if it is already here — the rule is about what gets ADDED.

- `docs/audit/AUDIT_SYSTEM_AUDIT.md` — full audit-system architecture + migration phases.
- `docs/recce/AUDIT_PHASE_C_RECCE.md` — bucket-by-bucket migration inventory.
- `docs/audit/AUDIT_ADVICE_RETIREMENT_PLAN.md` — terminal step for Phase C.
- `docs/audit/HIBERNATE6_CASCADE_AUDIT.md` — HB6 upgrade cascade audit.
