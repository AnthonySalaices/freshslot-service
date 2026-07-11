# Migrating a codebase off `Instant.now()` — the injected-time playbook

How to take an existing service whose code calls `Instant.now()` (or any ambient
time API) directly and migrate it to the pattern this repo uses: **time is a
constructor-injected dependency, resolved once per request, overridable per
request in pre-production**. The payoff is what this repo's test suite
demonstrates — decision tables that pin exact instants (DST boundaries,
inclusive cutoffs, TTL expiries to the second) and stay green forever, with no
sleeps and no time-of-day flakiness.

Written for any Spring service. **None of this requires Spring Boot** — see
[§8](#8-doing-this-in-plain-spring-not-boot) for the plain-Spring (and
no-Spring) variants.

## 1. The target architecture (what this repo does)

Three small pieces:

```
ClockConfig      one @Bean java.time.Clock — the base clock
                 (Clock.systemUTC(), or Clock.fixed(...) when FIXED_CLOCK is set)

RequestClock     the ONLY thing business code asks for "now".
                 now() returns: the X-Test-Clock header's instant when the
                 test-clock profile is active AND the current request carries
                 the header; otherwise baseClock.instant().

test-clock       a Spring profile. Production runs WITHOUT it; the header is
                 then ignored entirely. The override cannot exist in prod.
```

Two style rules make it stick:

- **Services resolve `now` once per request and pass the `Instant` down.**
  Domain code takes `Instant now` as a parameter — it never holds a clock, so
  it stays pure and trivially unit-testable
  (`BookingRules.checkBookable(slot, tier, now)`).
- **`java.time.Clock` is the seam, not a homemade interface.** It's in the JDK
  precisely for this; `Clock.fixed()` / `Clock.offset()` cover unit tests
  without any mocking library.

## 2. Phase 0 — inventory

Find every ambient-time call. The usual suspects:

```bash
grep -rnE 'Instant\.now\(|System\.currentTimeMillis\(|new Date\(\)|Calendar\.getInstance\(|(Local(Date|Time|DateTime)|ZonedDateTime|OffsetDateTime|Year|YearMonth)\.now\(' \
  --include='*.java' src/main
```

Then the **hidden** clocks, which greps don't catch:

| where | ambient time hides in | migration hook |
|---|---|---|
| Hibernate | `@CreationTimestamp`, `@UpdateTimestamp` | set values in code from the injected instant (this repo's entities do) |
| Spring Data auditing | `@CreatedDate`, `@LastModifiedDate` | register a `DateTimeProvider` backed by your clock |
| Database | `DEFAULT CURRENT_TIMESTAMP`, `NOW()` in SQL | move to application-supplied values |
| Caffeine / Guava caches | TTL expiry uses its own `Ticker` | usually **keep** process time (see §5), or inject a `Ticker` |
| JWT libraries | jjwt has a `Clock` hook for `exp`/`nbf` | configure it |
| `@Scheduled` / Quartz | triggers fire on real time | keep the trigger real; inject the clock into the *decision* inside the job |
| Metrics/logging | timestamps, `System.nanoTime()` latency | **exempt** — infrastructure time (see classification) |

Classify every hit into three buckets:

- **(a) business time** — feeds a rule, a comparison, a stored domain
  timestamp, a TTL a customer can observe. *Must migrate.*
- **(b) infrastructure time** — log lines, metrics, latency measurement,
  internal cache eviction. *Usually stays ambient — but write the decision
  down.* (This repo: the read-cache's 30s TTL runs on process time, and any
  request carrying a test header bypasses the cache; that pairing is what
  keeps the two time domains from contaminating each other.)
- **(c) library-internal** — migrate via the library's own clock hook, not by
  wrapping it.

`System.nanoTime()` is monotonic elapsed-time measurement, not wall time —
never migrate it.

## 3. Phase 1 — introduce the seam

1. Add the `Clock` bean and the `RequestClock` accessor (copy this repo's
   `time/ClockConfig.java` and `time/RequestClock.java`; together they are
   ~80 lines).
2. For code that today reaches time from static contexts and can't be
   constructor-injected yet, add a **temporary** `TimeSource.now()` static
   holder that delegates to the bean (set at startup). Mark it `@Deprecated`
   from day one — it exists so migration PRs can stay small, and Phase 4's
   enforcement will flush it out.

## 4. Phase 2 — mechanical migration, inside-out

Order matters; migrate **domain first, edges last**:

1. **Domain/rules classes:** change signatures to take `Instant now` (or
   `LocalDate today`, already zoned) as parameters. Pure functions; unit tests
   pass fixed instants directly.
2. **Application services:** inject `RequestClock`; resolve
   `Instant now = clock.now()` **once** at the top of each transaction-shaped
   method; thread the value through. One request = one "now" — this also kills
   a real bug class where a request straddling midnight computes two different
   "today"s.
3. **Controllers/jobs:** controllers pass nothing (services own it); scheduled
   jobs inject the base `Clock` (no request context exists there).
4. Keep each PR to one package/feature and run the full suite between merges —
   this is behavior-preserving refactoring, so any test movement is a smell.

## 5. Phase 3 — the request override

Add the header override **gated behind a profile** (`test-clock` here):

- Parse `X-Test-Clock` as a strict ISO-8601 instant; a malformed value is a
  400 in your standard error envelope, not a silent fallback.
- Resolution order: header (if profile active) → `FIXED_CLOCK` env (whole
  process) → system clock.
- Decide the cache interaction explicitly: pinned-time requests must not read
  or populate real-time caches (this repo: header ⇒ `X-Cache-Status: BYPASS`).
- Document loudly that production deploys run without the profile. If your
  deploy tooling can assert "profile X absent in prod", wire that check.

## 6. Phase 4 — enforcement, so it never regresses

Pick one (or layer them):

- **ArchUnit test** (nicest for Spring codebases):

  ```java
  @AnalyzeClasses(packages = "com.yourco.yourservice")
  class TimeDisciplineTest {
      @ArchTest
      static final ArchRule noAmbientTime = noClasses()
          .that().resideOutsideOfPackage("..time..")
          .should().callMethod(Instant.class, "now")
          .orShould().callMethod(System.class, "currentTimeMillis")
          .orShould().callMethod(LocalDate.class, "now")
          .orShould().callMethod(LocalDateTime.class, "now")
          .orShould().callMethod(ZonedDateTime.class, "now")
          .orShould().callMethod(OffsetDateTime.class, "now");
  }
  ```

- **forbidden-apis Maven plugin** (`de.thetaphi:forbiddenapis`) with a
  signatures file listing the same methods — fails the build, no test needed.
- **Error Prone** custom check if you already run it.

Whitelist exactly two places: the `time` package itself, and bucket-(b)
infrastructure call sites (annotate or list them — the point is that adding a
new ambient call is a *reviewed decision*, not a habit).

## 7. Phase 5 — what your tests can now do

- Unit tests: `Clock.fixed(instant, UTC)` or plain `Instant` parameters. No
  Mockito time-mocking, no `Thread.sleep`.
- Black-box tests: pin the header per request — every time rule becomes a
  decision-table row (see `../freshslot`'s tables: DST spring-forward rows,
  inclusive-boundary pairs, hold expiry at +600s vs +601s as *two pinned
  clocks*, never a sleep).
- Two-clock TTL pattern: create at clock T, read at clock T+TTL and T+TTL+1s.
  Deterministic forever.

**Threading gotchas:** a `ThreadLocal`/`RequestContextHolder`-based override
does not cross `@Async`, `CompletableFuture`, or executor boundaries. Either
pass the resolved `Instant` value into the async work (preferred — values
travel, contexts don't), or install a `TaskDecorator` that propagates the
request attributes. Same rule for reactive: put the instant in the Reactor
`Context`, don't reach for a holder.

## 8. Doing this in plain Spring (not Boot)

**Yes — the pattern is Spring-core, not Boot.** Boot contributed only
conveniences here; each has a one-line classic equivalent:

| this repo (Boot) | plain Spring equivalent |
|---|---|
| `@SpringBootApplication` auto-config | your existing `@Configuration` / XML — add one `@Bean Clock` (or `<bean class="java.time.Clock" factory-method="systemUTC"/>`) |
| `application.yaml` + `@ConfigurationProperties` | `@PropertySource` + `@Value`, or `Environment.getProperty` |
| profile via `--spring.profiles.active=test-clock` | identical concept, set via `-Dspring.profiles.active=test-clock`, `web.xml` `<context-param>spring.profiles.active</context-param>`, or `ConfigurableEnvironment.setActiveProfiles(...)` — profiles are a spring-core feature |
| `RequestContextHolder` (used by `RequestClock`) | same class, from **spring-web** — populated automatically by `DispatcherServlet`; in a non-MVC servlet app register a `RequestContextListener` in `web.xml` |
| Boot's automatic `Filter` registration | register the filter in `web.xml` or a `WebApplicationInitializer` |
| `FIXED_CLOCK` env read in `ClockConfig` | identical — plain `System.getenv` |

Minimal plain-Spring wiring:

```java
@Configuration
public class TimeConfig {
    @Bean
    public Clock baseClock() {
        String fixed = System.getenv("FIXED_CLOCK");
        return (fixed == null || fixed.isBlank())
                ? Clock.systemUTC()
                : Clock.fixed(Instant.parse(fixed), ZoneOffset.UTC);
    }

    @Bean
    public RequestClock requestClock(Clock baseClock, Environment env) {
        return new RequestClock(baseClock, env);  // same class as this repo's
    }
}
```

`RequestClock` itself compiles against spring-web + the servlet API only —
nothing Boot.

### Plain-Spring specifics that actually bite

**Servlet namespace.** Spring 6 / spring-web 6.x uses `jakarta.servlet.*`;
Spring 5 and older containers use `javax.servlet.*`. This repo's
`RequestClock` imports `jakarta.servlet.http.HttpServletRequest` — on Spring
5.x change that one import; nothing else differs.

**Making `RequestContextHolder` work outside Spring MVC.** If requests reach
you through `DispatcherServlet`, the holder is populated already. If your
servlets/filters sit outside MVC, register the listener:

```xml
<!-- web.xml -->
<listener>
  <listener-class>org.springframework.web.context.request.RequestContextListener</listener-class>
</listener>
```

or in a `WebApplicationInitializer`:
`servletContext.addListener(new RequestContextListener());`

**Profile activation, all the classic ways** (pick one):

```xml
<!-- web.xml, per environment -->
<context-param>
  <param-name>spring.profiles.active</param-name>
  <param-value>test-clock</param-value>
</context-param>
```

```bash
# JVM flag on the pre-prod app server
-Dspring.profiles.active=test-clock
```

The production `web.xml`/launch script simply omits it — same guarantee as
Boot: the override path is never active in prod. In code, gate with
`env.acceptsProfiles(Profiles.of("test-clock"))` (Spring 5.1+) instead of
Boot-era `matchesProfiles`.

**XML-config teams** — the whole seam without a line of Java config:

```xml
<bean id="baseClock" class="java.time.Clock" factory-method="systemUTC"/>
<bean id="requestClock" class="com.yourco.time.RequestClock">
  <constructor-arg ref="baseClock"/>
</bean>
```

(For the `FIXED_CLOCK` variant, keep a tiny `ClockFactoryBean` that checks the
env var — factory beans predate Boot by a decade and this is their job.)

**Spring Data JPA auditing without Boot.** `@EnableJpaAuditing` works in any
`@Configuration`; point it at your clock so `@CreatedDate`/`@LastModifiedDate`
join the migration:

```java
@Configuration
@EnableJpaAuditing(dateTimeProviderRef = "auditingDateTimeProvider")
class AuditConfig {
    @Bean
    DateTimeProvider auditingDateTimeProvider(RequestClock clock) {
        return () -> Optional.of(clock.now());
    }
}
```

**`@Scheduled` without Boot** needs `@EnableScheduling` (or
`<task:annotation-driven/>`) — unchanged by this migration; jobs inject the
base `Clock` bean directly since no request context exists on scheduler
threads.

**Testing with spring-test (no Boot test slices).** `@ActiveProfiles` and
context configs are spring-test features:

```java
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = {TimeConfig.class, ...})
@ActiveProfiles("test-clock")
class CutoffRulesTest { ... }
```

and for controller-level tests, `MockMvcBuilders.standaloneSetup(controller)`
plus `.header("X-Test-Clock", instant.toString())` exercises the override
end-to-end without a container.

**Filter ordering in `web.xml`.** If you implement the override as a filter
(rather than reading the header lazily like this repo's `RequestClock`),
declare it before any filter that consumes time — `web.xml` filter order is
declaration order, there is no `@Order` to save you.

### Below Spring entirely

If the app is **not even a servlet app** (or not Spring at all),
drop `RequestContextHolder` for a plain `ThreadLocal<Instant>` set/cleared by
whatever request boundary you do have (a servlet `Filter`, a gRPC interceptor,
a message-listener wrapper):

```java
public final class TestClockContext {
    private static final ThreadLocal<Instant> OVERRIDE = new ThreadLocal<>();
    public static void set(Instant instant) { OVERRIDE.set(instant); }
    public static void clear() { OVERRIDE.remove(); }
    static Instant get() { return OVERRIDE.get(); }
}
```

The load-bearing idea is framework-free: `java.time.Clock` is a JDK
abstraction, "resolve now once per request and pass the value" is a calling
convention, and the profile gate is just "don't construct the override path in
production wiring". Spring (any flavor) only supplies dependency injection and
a request boundary to hang the header on.

## 9. Suggested rollout order for a real service

1. Land Phase 1 (seam + enforcement rule in *warn* mode) — zero behavior change.
2. Migrate the highest-value rule cluster first (whatever your cutoff/expiry
   equivalent is) and add its pinned-clock tests — this pays for the project
   immediately.
3. Sweep the remaining bucket-(a) sites package by package; flip enforcement
   to *fail*.
4. Land the profile-gated header override in pre-prod; wire your black-box
   suite to it.
5. Delete the deprecated static `TimeSource`. Done when the ArchUnit rule
   passes with an empty whitelist (plus your documented bucket-(b) list).
