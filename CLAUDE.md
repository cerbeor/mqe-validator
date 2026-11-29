# mqe-validator

Core business logic for the Message Quality Evaluator — determines what immunization data is valid and
what has quality problems. See `../CLAUDE.md` for how this fits with the other MQE repos.

- GitHub: immregistries/mqe-validator
- Maven: `groupId org.immregistries`, `artifactId mqe-validator`, packaging `jar`
- Java: 1.8
- Depends on: `mqe-hl7-util` (data model), `codebase-client`, `lonestar` (client), smartystreets SDK,
  libphonenumber, joda-time, commons-lang3, reflections
- Consumed by: `mqe-message-hub`, and externally by the **Data-at-Rest (DAR)** project — which reads data
  extracted from an Immunization Information System (IIS) and runs it through this validator to evaluate
  data quality
- Status: the most actively touched of the four MQE repos; last commit 2023-12-20

## Local build note

As of 2026-08-24, `mvn compile test-compile` (and `mvn test`) work again. The build had been broken because
`org.immregistries:codebase-client` and `org.immregistries:lonestar:jar:client:4.4.2` are private artifacts,
not on Maven Central and not cached in `~/.m2` by default — `lonestar` in particular is produced as a jar
side-artifact (classifier `client`) of building the separate `LoneStarVaccineForecaster` repo (`war`
packaging), not published anywhere.

To build from scratch in a fresh environment:
1. Clone `immregistries/codebase-client`, check out tag `v3.0.0`, `mvn install -Dgpg.skip=true` (the gpg-sign
   plugin execution is for the real release pipeline and has no key available locally).
2. Build `LoneStarVaccineForecaster` (checked out separately, e.g. `C:\dev\immregistries\LoneStarVaccineForecaster`)
   with `mvn package` — **not** `mvn install`, since the war-plugin build binds Tomcat-deploy steps
   (`maven-antrun-plugin`/`maven-resources-plugin`) to the `pre-integration-test` phase that need
   `${env.CATALINA_BASE}` and aren't relevant here. Then install just the produced client jar directly:
   `mvn install:install-file -Dfile=target/lonestar-4.4.2-client.jar -DpomFile=pom.xml -Dclassifier=client
   -DgroupId=org.immregistries -DartifactId=lonestar -Dversion=4.4.2`.
3. `mvn compile test-compile` in `mqe-validator` now resolves both.

This project, `codebase-client`, and `LoneStarVaccineForecaster` are now aligned on `codebase-client` 3.0.0
(previously `mqe-validator` pinned `2.3.1` while `LoneStarVaccineForecaster` pinned a nonexistent `2.3` —
the two were already out of sync before this repo's build ever failed). `3.0.0` renamed
`javax.xml.bind` → `jakarta.xml.bind`; `LoneStarVaccineForecaster`'s pom was updated to depend on
`org.glassfish.jaxb:jaxb-runtime` (jakarta) instead of the old `javax.xml.bind`/`com.sun.xml.bind` 2.2.11
triplet. Neither `mqe-validator` nor `LoneStarVaccineForecaster` reference JAXB packages directly in their own
source — it's only pulled in transitively to back `codebase-client`'s generated classes — so no source changes
were needed in either repo, only pom dependency swaps. **The previously-needed
`--add-opens java.base/java.lang=ALL-UNNAMED` workaround is gone**: the modern jakarta JAXB runtime doesn't do
the reflective bytecode injection the old bundled 2.2.11 impl did, confirmed by a clean `mvn test` run with no
extra JVM args.

Separately, `mvn test` currently has 4 pre-existing failures (`ImplementationDocumentationTest`,
`ValidationRuleTest.AllPatientRules`, `ValidationRulesOverlapTest.patientHasDuplicate`/`vaccinationHasDuplicate`)
— these look unrelated to the library/version work (content/count mismatches in detection coverage and rule
overlap, not JAXB/classpath errors), most likely just never caught because the build has been broken since
2023. Not yet root-caused. One part was found (2026-11-27): the MQE0753 duplicate in `patientHasDuplicate`
came from two vaccine evaluation rules being active at once. That is fixed (see "Vaccine evaluation" below).
The overlap tests still fail on real overlaps between other rules, and which duplicate they report varies
between runs.


If IntelliJ reports `NoClassDefFoundError: org/apache/commons/lang/time/DateUtils`, reload the Maven project.
commons-lang 2.6 comes in transitively through `cdsi-engine`; it is not a Java version problem.

## Code tables (`Compiled.xml`)

There are three copies of `Compiled.xml`, read by two different loaders. Keep them identical:
- root `Compiled.xml`: MQE's own code tables (CVX age/date ranges and so on), read from the working directory.
- `src/main/resources/Compiled.xml`: Lonestar's CVX map (`CvxCodes`, used by `VaccineEvaluation`) loads
  `/Compiled.xml` from the classpath. This copy ships in the jar and takes precedence over the one inside the
  Lonestar jar.
- `src/test/resources/Compiled.xml`: the same classpath lookup during tests, because test resources come first.

As of 2026-11-28 they include CVX 325 and 328 to 334, so every CVX code in the CDSi 4.64 supporting data is
known to MQE. 70 codes MQE knows (immune globulins, skin tests, pandemic influenza and others) are not in the
supporting data, and CDSi ignores those injections.

## Vaccine evaluation (`engine/rules/patient/VaccineEvaluation*`)

`VaccineEvaluation<I, R>` is an abstract `ValidationRule<MqePatient>`. It holds the shared logic: detection
registration, counting valid doses at 0/15/18/24 months, invalid-dose thresholds, and the 4:3:1:3:3:1:4
coverage detection. `I` is the forecaster's input type and `R` its forecast result type. Each subclass plugs
in a forecaster:
- `VaccineEvaluationStepIntoCDSi`: StepIntoCDSI (`cdsi-engine`). This is the **default**.
- `VaccineEvaluationLegacy`: Lonestar, counting invalid doses the original way (doses with `STATUS_INVALID`).
- `VaccineEvaluationLonestar`: extends Legacy and counts invalid doses with `DoseInjectionTracer`.

Rules:
- **Never put `@ValidationRuleEntry` on the abstract class.** `ValidationRuleEntityLists` calls `newInstance()`
  on every annotated class, and an abstract one breaks rule loading for the whole validator.
- **Disease names differ per engine.** CDSi uses `"Pneumococcal"` and Lonestar uses `"Pneumo"`. Subclasses
  return their own label from `getDiseaseLabel(Disease)`; don't hard-code labels in the base class.
- At the 24-month assessment, `createForecasterInput` must only include doses given before that age
  (`age == null || adminDate.isBefore(age)`). The assessment date must always be set, even with no
  vaccinations, or CDSi throws an NPE.

**Choosing the engine.** All three subclasses are registered rules, and `RulePairBuilder` keeps exactly one
running. The others are added to the disabled rules, and that choice survives `setDisabledRules` /
`configure(codes, disabledRules)`. Consumers such as DAR and `mqe-message-hub` select the engine with:
```java
MessageValidator.INSTANCE.useVaccineEvaluation(VaccineEvaluationLonestar.class); // or RulePairBuilder.INSTANCE
```
The default is `RulePairBuilder.DEFAULT_VACCINE_EVALUATION` (StepIntoCDSi). The setting is JVM-wide, because
the rule state is static. Call it **before** `configure(codes, ...)`: `resetRules()` rebuilds the full rule
list and drops any MQE-code filter. Tests that change the engine must restore the default in a `finally`
block.

**Open decisions (deliberately not changed yet):**
- How invalid doses are counted. Both engines count shots given, not antigen records. A shot is invalid
  if the engine rejected it for **at least one antigen**, even if it is valid for another, and a combination
  shot counts once. Extra doses given after a series is complete are not invalid. CDSi (`findInvalidDoses`):
  `NOT_VALID`/`SUB_STANDARD` in the best patient series (`EXTRANEOUS` is not invalid). Lonestar
  (`VaccineEvaluationLonestar`): injections traced by `DoseInjectionTracer` to a `STATUS_INVALID` dose.
  Injections Lonestar reports no dose for are not invalid. `VaccineEvaluationLegacy` counts `STATUS_INVALID`
  dose records instead, so a combination shot counts once per invalid antigen, and with combination vaccines
  Lonestar returns each invalid record twice, doubling the count.
  `VaccineEvaluationComparisonTest.KNOWN_DIFFERENCES` lists the remaining CDSi/Lonestar differences, including
  DTaP-HepB-IPV (CVX 110) scenarios. All of them are engine rules: Lonestar rejects HepB at 4 months and IPV at
  15 months, while CDSi accepts them.
- CDSi drops CVX codes that aren't in the Lonestar CVX map, as Lonestar does. This is intended for now;
  unrecognised CVX codes are expected to be handled elsewhere.
- The debug output (`printAllFields` / `printSummary` calls) is commented out in the engines.

**Tests.** `VaccineEvaluationFixedBirthDateTest` uses `VaccinationHistoryFixture`: a fixed, midnight birth
date, doses given as months after birth, `fullSchedule()`, and whole-day shifts. Use it for new tests rather
than `Calendar.getInstance()` / `new Date()`. Patients based on "now" with a time of day made the older
tests flaky depending on when they ran. Test classes must be named `*Test`, because surefire doesn't run
`*Tester` classes.

## Detection documentation

Every possible data-quality observation MQE can raise is one entry in the `Detection` enum
(`src/main/java/org/immregistries/mqe/validator/detection/Detection.java`, ~700 entries) — think of it as
the full vocabulary of "notes" MQE can play. A `Detection` is just `(VxuField, DetectionType, SeverityLevel,
MqeCode)`; the human-readable message is generated at runtime from those parts. It says *what field, what
kind of problem*, but not *what it means* or *how it's actually detected* — that's documented separately in
two places, both of which existed as unused scaffolding in the codebase before 2026-08:

1. **`@Documentation("...")` on the `Detection` constant** — one line describing the *concept*, independent
   of any rule. Add it directly above the enum constant.
2. **`ImplementationDetail` on the rule that raises it** — in the `ValidationRule` subclass, the
   `ImplementationDetail` returned by `addRuleDetection(Detection.X)` carries `implementationDescription`
   (what this specific rule checks), `whyToFix` (why it matters), and `howToFix` (how a submitter resolves
   it). See `PatientAddressIsValid` and `VaccinationAdminDateIsBeforeLotExpirationDate` for fully worked
   examples of both layers.

**`docs/detections/*.md`** is generated from these two sources (via `DetectionMarkdownGenerator`, a test-scope
class) and checked into the repo, browsable directly on GitHub — this is how technical staff (not just
engineers) can look up what a detection means and how it's implemented without reading Java. It's a build
artifact, not hand-maintained: see `docs/detections/README.md` for the regenerate command.
`DetectionDocsUpToDateTest` fails the build if the checked-in files fall out of sync with the code, so
**whenever you add a `Detection`, change one's `@Documentation`, or touch a rule's `ImplementationDetail`,
regenerate `docs/detections/` and commit the result.**
Renaming a rule class, or changing which rules are registered, also changes the generated docs. Two things to
watch when regenerating: run `mvn test-compile` first so `target/classes` isn't stale, and note that
`dependency:build-classpath` needs the `maven-dependency-plugin`, which isn't in the offline cache by default.
If the generator rewrites only whitespace or line endings in other files (seen in `patient.md` and
`vaccination.md`), discard those changes.

Coverage is being backfilled incrementally, not all at once — as of 2026-08-11, 20 of ~692 detections have
`@Documentation`, and 440 are wired to an active rule (the rest are defined but not yet raised by anything).
`docs/detections/index.md` has current counts.
