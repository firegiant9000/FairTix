# P14: RestClient migration prerequisites for the reCAPTCHA client

Scope: read-only mapping. No live provider calls, no timeout-policy change, no source edits.
Base `52142940`. pom pins Spring Boot 4.2.0 (`backend/pom.xml:8`); `CLAUDE.md` says 4.1.3 (stale).
Paths below are under `backend/src/main/java/com/fairtix/` (main) and `backend/src/test/java/com/fairtix/` (test).

**Mockable boundary: yes.** `RecaptchaService` has a package-private constructor taking the `RestTemplate` (`auth/application/RecaptchaService.java:40`), and `RecaptchaServiceTest` already uses it with Mockito. No live call is needed to trace behaviour.

## 1. Current behaviour

Client construction: the public `@Autowired` constructor (`RecaptchaService.java:32-38`) calls `new RestTemplate()` (`:37`). There is no `RestTemplate`, `RestClient` or builder bean anywhere in `src` (grep for `RestTemplate|RestClient` finds only this class). No timeout is set anywhere, so connect and read timeouts are whatever the default `RestTemplate` request factory applies (the values were not measured). The provider URL is a constant (`:25`). `enabled`, `failure-threshold` and `secret` come from `application.properties:76-78`; the test profile sets enabled=false (`src/test/resources/application.properties:40`).

Test class: `auth/application/RecaptchaServiceTest` (all rows below use it unless noted).

| Case | Result (main file:line) | Proving test |
|---|---|---|
| Success (`success=true`) | returns normally (`RecaptchaService.java:105`) | `assertValidToken_succeeds_whenGoogleReturnsSuccess` |
| Score below threshold | not handled. Only `success` is read (`:105`); no score or action field is used, so this is a v2 flow and `failure-threshold` counts failed logins (`:61`), not scores | no test |
| Provider `success=false` | `InvalidCaptchaException` (`:79-80`, from `verifyToken` false at `:105`) | `assertValidToken_throwsInvalidCaptcha_whenGoogleReturnsFalse` |
| Null body | `false` (`:101-102`) -> `InvalidCaptchaException` | `assertValidToken_throwsInvalidCaptcha_whenResponseBodyNull` |
| HTTP 4xx | default `RestTemplate` error handler throws an HTTP-status exception, not `ResourceAccessException`. It falls into `catch (Exception)` (`:109-111`): log, `false`, `InvalidCaptchaException` (fail closed). Inferred from Spring defaults, not run | no test (only a generic `RuntimeException`: `assertValidToken_throwsInvalidCaptcha_onOtherException`) |
| HTTP 5xx | same path as 4xx (`:109-111`). A provider outage on 5xx therefore reads as a bad token, not as "unavailable" | no test |
| Connect or read timeout | I/O failures are wrapped in `ResourceAccessException` -> `catch` at `:106-108` -> `RecaptchaUnavailableException` -> HTTP 503 `CAPTCHA_UNAVAILABLE` (`config/GlobalExceptionHandler.java:342-346`) | `assertValidToken_throwsRecaptchaUnavailable_whenApiUnreachable` (simulates "Connection refused"; no read-timeout case) |
| Malformed JSON | message-conversion error is a non-I/O exception -> `catch (Exception)` (`:109-111`) -> `InvalidCaptchaException` | no test |
| Disabled | `assertValidToken` returns at once (`:71-73`) | `assertValidToken_skips_whenDisabled`, `isEnabled_returnsFalse_whenDisabled` |
| Enabled, secret blank | `isEnabled()` is false (`:55-57`), so verification is skipped (fail open here; `fraud/api/StepUpController.java:68-70` fails closed). Startup warning at `:47-52` | `isEnabled_returnsFalse_whenSecretBlank`; warning has no test |
| Enabled, token null/blank | `CaptchaRequiredException` (`:75-77`) | `assertValidToken_throwsCaptchaRequired_whenTokenNull`, `..._whenTokenBlank` |

Callers: `auth/application/AuthService.java:144-145` and `fraud/api/StepUpController.java:76`.

## 2. Prerequisites matrix for RestClient

| Prerequisite | Current state | Risk |
|---|---|---|
| `RestClient.Builder` bean or customizer to inject | Absent. No client bean exists; the service builds its own (`RecaptchaService.java:37`). Boot's auto-configured builder needs a Boot restclient module that is not in `pom.xml` (starters at `pom.xml:51-180`; only `spring-boot-starter-webmvc`) | Medium: adding a dependency needs approval (`CLAUDE.md` rule). Fallback: `RestClient.builder()` from `spring-web`, already transitive |
| Timeout config (Boot `HttpClientSettings` / `ClientHttpRequestFactorySettings`-style, or `requestFactory(...)`) | Absent; no timeouts today (see section 1) | High: moving to RestClient picks a different default request factory, which can change the effective timeouts silently. "No timeout-policy change" means pinning today's effective values first, and they are unmeasured |
| Error mapping equal to today's | Present only as the `catch` ladder (`:106-111`). RestClient's `retrieve()` raises its own status exceptions by default; `defaultStatusHandler(...)` exists to override (`RestClient$Builder`) | Medium: the 4xx/5xx and malformed-JSON rows have no tests, so a regression is invisible. Keep the "5xx -> Invalid" quirk or change it knowingly (it is a behaviour change) |
| Test seam: `MockRestServiceServer.bindTo(RestClient.Builder)` | Absent for RestClient. Today's seam is a Mockito `RestTemplate` through the package-private constructor (`:40`; `RecaptchaServiceTest.java:22-28`). The test constructors would need updating (`StepUpFailClosedTest.java:52` is a `@MockitoSpyBean` on the real bean, so it is unaffected) | Low: the API exists; the constructor change breaks every `RecaptchaServiceTest` helper |
| Request/response body shape | `postForEntity(..., Map.class)` with form body (`:91-99`) | Low: raw `Map` becomes `.body(Map.class)`/a record; keep the form `Content-Type` |

New tests needed first (offline, `MockRestServiceServer` or fakes): 4xx, 5xx, malformed JSON, read timeout (a throwing `ClientHttpRequestFactory`), score-field-ignored.

Verified against jars in `~/.m2`:
- `spring-web-7.1.0` (Spring Framework version for Boot 4.2.0): `RestClient`, `RestClient.Builder` with `requestFactory`, `defaultStatusHandler` (two overloads), `requestInterceptor`, `requestInitializer`, `build`; `JdkClientHttpRequestFactory`, `SimpleClientHttpRequestFactory` (via `unzip -l` and `javap`).
- `spring-test-7.1.0`: `MockRestServiceServer.bindTo(RestClient.Builder)` and `createServer(RestClient.Builder)` exist (`javap`).

## 3. SchedulerLockCoverageTest

No constraint on this class or its beans. It only scans `com.fairtix` classes for `@Scheduled` methods lacking a unique `@SchedulerLock` (`config/SchedulerLockCoverageTest.java:26-59`); `RecaptchaService` has no `@Scheduled`. It is in the verify command only as a sanity check (it loads classes uninitialised, so a new bean cannot break it).

## 4. Not verified

- Boot 4.2 client names (`HttpClientSettings`, `ClientHttpRequestFactorySettings`, `ClientHttpRequestFactoryBuilder`, `RestClientCustomizer`, the auto-configured `RestClient.Builder`): the Boot restclient/http-client jars are not in `~/.m2` (no `spring-boot-restclient` or `spring-boot-http-client`; `spring-boot-4.2.0.jar` has no `org/springframework/boot/http/client/`). Names from memory only; resolve them after the dependency is approved.
- Effective default connect/read timeouts of `new RestTemplate()` in Spring 7.1: not measured.
- 4xx/5xx/malformed-JSON/timeout exception types are inferred from Spring's documented defaults, not exercised.
- RestClient wrapping I/O errors as `ResourceAccessException`: assumed to match RestTemplate; not run.
- Behaviour against the real Google endpoint: deliberately not called.
- Gate: `./mvnw -B test -Dtest=SchedulerLockCoverageTest,RecaptchaServiceTest` -> BUILD SUCCESS, Tests run: 14, Failures: 0, Errors: 0, Skipped: 0 (13 + 1).
