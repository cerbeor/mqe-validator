package org.immregistries.mqe.validator.engine.rules.patient;

import static org.junit.Assert.assertEquals;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.immregistries.mqe.validator.detection.Detection;
import org.immregistries.mqe.vxu.MqeMessageReceived;
import org.joda.time.DateTime;
import org.junit.Test;

/**
 * Compares {@link VaccineEvaluationStepIntoCDSi} with {@link VaccineEvaluationLonestar} on the same
 * fixed-birth-date histories (see {@link VaccinationHistoryFixture}).
 *
 * The two engines apply different clinical rules (CDSi supporting data vs Lonestar's own schedule),
 * so some differences are expected. Each one is listed in {@link #KNOWN_DIFFERENCES} with the dose causing it;
 * any other difference fails the test.
 */
public class VaccineEvaluationComparisonTest {

  /** Scenario name -> detections raised by only one of the two engines, and why. */
  private static final Map<String, Set<Detection>> KNOWN_DIFFERENCES = new LinkedHashMap<>();

  /*
   * Why the invalid-dose counts differ, per dose (birth 2015-01-01, full schedule). Both are
   * differences in the engines' clinical rules:
   *
   *   HepB at 4 months   Lonestar: invalid "before valid date"   CDSi: VALID
   *   IPV at 15 months   Lonestar: invalid "before valid date"   CDSi: VALID
   *
   * Doses both engines treat the same: DTaP at 23 and 47 months and IPV at 23 months are invalid
   * (too young); HepB at 15 months is an extra dose after the series is complete and is not invalid
   * in either (CDSi EXTRANEOUS, Lonestar reports no dose for it).
   *
   * Full schedule: CDSi 3 invalid doses, Lonestar 5.
   */
  static {
    Set<Detection> threeVsFive = EnumSet.of(
        Detection.VaccineEvaluationHasInvalidDoses4orMore,
        Detection.VaccineEvaluationHasInvalidDoses5orMore);
    KNOWN_DIFFERENCES.put("full schedule", threeVsFive);
    for (int days : new int[] {-1, 1, 15}) {
      KNOWN_DIFFERENCES.put("full schedule shifted " + days + " days", threeVsFive);
    }
    // HepB at 4 months: CDSi 0, Lonestar 1
    KNOWN_DIFFERENCES.put("only cvx 08", EnumSet.of(Detection.VaccineEvaluationHasInvalidDoses1orMore));
    // IPV at 15 months: CDSi 1, Lonestar 2
    KNOWN_DIFFERENCES.put("only cvx 10", EnumSet.of(Detection.VaccineEvaluationHasInvalidDoses2orMore));
    // DTaP-HepB-IPV: Lonestar also rejects the HepB part of the 4-month shot (CDSi 1, Lonestar 2)
    KNOWN_DIFFERENCES.put("cvx 110 at birth + 2/4/6 months", EnumSet.of(Detection.VaccineEvaluationHasInvalidDoses2orMore));
    KNOWN_DIFFERENCES.put("cvx 110 at 1 month + 2/4/6 months", EnumSet.of(Detection.VaccineEvaluationHasInvalidDoses2orMore));
    // same HepB rule: CDSi has 3 valid HepB doses and 0 invalid, Lonestar 2 valid HepB and 1 invalid
    KNOWN_DIFFERENCES.put("cvx 110 at 2/3/4 months", EnumSet.of(Detection.VaccineEvaluationHasInvalidDoses1orMore,
        Detection.VaccineEvaluationAt18MonthsHepb3, Detection.VaccineEvaluationAt24MonthsHepb3));
  }

  private static Map<String, VaccinationHistoryFixture> scenarios() {
    Map<String, VaccinationHistoryFixture> s = new LinkedHashMap<>();
    s.put("full schedule", full());
    s.put("from 12 months only", full().keep((i, cvx) -> i >= 19)); // doses 0-18 are the infant doses
    Random rnd = new Random(42);
    s.put("random subset", full().keep((i, cvx) -> rnd.nextBoolean()));
    s.put("every other dose", full().keep((i, cvx) -> i % 2 == 0));
    s.put("unknown cvx codes",
        VaccinationHistoryFixture.bornOnDefaultDate().at(2, "0157").at(4, "notAcvx").at(6, "066"));
    s.put("identified differences", VaccinationHistoryFixture.bornOn(2016, 11, 27)
        .at(0, "08").at(23, "20").at(47, "20").at(15, "10").at(23, "10"));
    for (String cvx : new String[] {"08", "20", "10", "17", "122", "133", "94", "83"}) {
      s.put("only cvx " + cvx, full().keep((i, c) -> c.equals(cvx)));
    }
    for (int days : new int[] {-1, 1, 15}) {
      s.put("full schedule shifted " + days + " days", full().shiftedByDays(days));
    }
    s.putAll(combinationScenarios());
    return s;
  }

  /** Histories with only DTaP-HepB-IPV (CVX 110) shots. */
  private static Map<String, VaccinationHistoryFixture> combinationScenarios() {
    Map<String, VaccinationHistoryFixture> s = new LinkedHashMap<>();
    s.put("cvx 110 at 2/4/6 months", VaccinationHistoryFixture.bornOnDefaultDate().at(2, "110").at(4, "110").at(6, "110"));
    s.put("cvx 110 at birth + 2/4/6 months",
        VaccinationHistoryFixture.bornOnDefaultDate().at(0, "110").at(2, "110").at(4, "110").at(6, "110"));
    s.put("cvx 110 at 1 month + 2/4/6 months",
        VaccinationHistoryFixture.bornOnDefaultDate().at(1, "110").at(2, "110").at(4, "110").at(6, "110"));
    s.put("cvx 110 at 2/3/4 months", VaccinationHistoryFixture.bornOnDefaultDate().at(2, "110").at(3, "110").at(4, "110"));
    return s;
  }

  /** Exact invalid-dose count, read from the engine instead of the threshold detections. */
  private static <I, R> int invalidDoseCount(VaccineEvaluation<I, R> rule, MqeMessageReceived m) throws Exception {
    I input = rule.createForecasterInput(m.getPatient(), m, VaccineEvaluation.getCvxToVaccineIdMap(), null);
    return rule.executeForecasterGetCountEvalMapAndInvalidDoseCount(input,
        rule.executeForecasterGetForecastList(input), new DateTime(m.getPatient().getBirthDate())).invalidDoseCount;
  }

  /**
   * A combination shot counts once if it is invalid for at least one antigen, even when valid for
   * another. Expected {CDSi, Lonestar} per scenario.
   */
  @Test
  public void combinationShotInvalidForAnyAntigenCountsOnce() throws Exception {
    Map<String, int[]> expected = new LinkedHashMap<>();
    expected.put("cvx 110 at 2/4/6 months", new int[] {0, 0});
    // shot at birth / 1 month: too early for DTaP and IPV (both engines), valid for HepB;
    // Lonestar also rejects the HepB part of the 4-month shot
    expected.put("cvx 110 at birth + 2/4/6 months", new int[] {1, 2});
    expected.put("cvx 110 at 1 month + 2/4/6 months", new int[] {1, 2});
    // Lonestar rejects the HepB part of the 4-month shot, CDSi accepts it
    expected.put("cvx 110 at 2/3/4 months", new int[] {0, 1});
    Map<String, String> actual = new LinkedHashMap<>(), wanted = new LinkedHashMap<>();
    for (Map.Entry<String, VaccinationHistoryFixture> scenario : combinationScenarios().entrySet()) {
      MqeMessageReceived m = scenario.getValue().build();
      actual.put(scenario.getKey(), "CDSi " + invalidDoseCount(new VaccineEvaluationStepIntoCDSi(), m)
          + ", Lonestar " + invalidDoseCount(new VaccineEvaluationLonestar(), m));
      int[] e = expected.get(scenario.getKey());
      wanted.put(scenario.getKey(), "CDSi " + e[0] + ", Lonestar " + e[1]);
    }
    assertEquals(wanted, actual);
  }

  private static VaccinationHistoryFixture full() {
    return VaccinationHistoryFixture.bornOnDefaultDate().fullSchedule();
  }

  private static Set<Detection> detect(VaccineEvaluation<?, ?> rule, MqeMessageReceived m) {
    return rule.executeRule(m.getPatient(), m).getValidationDetections().stream()
        .map(vr -> (Detection) vr.getDetection())
        .collect(Collectors.toCollection(() -> EnumSet.noneOf(Detection.class)));
  }

  /** Detections raised by exactly one of the two sets. */
  private static Set<Detection> difference(Set<Detection> a, Set<Detection> b) {
    Set<Detection> diff = EnumSet.noneOf(Detection.class);
    a.stream().filter(d -> !b.contains(d)).forEach(diff::add);
    b.stream().filter(d -> !a.contains(d)).forEach(diff::add);
    return diff;
  }

  @Test
  public void cdsiAndLonestarDifferOnlyByKnownEngineRules() {
    Map<String, String> unexpected = new LinkedHashMap<>();
    for (Map.Entry<String, VaccinationHistoryFixture> scenario : scenarios().entrySet()) {
      MqeMessageReceived m = scenario.getValue().build();
      Set<Detection> cdsi = detect(new VaccineEvaluationStepIntoCDSi(), m);
      Set<Detection> lonestar = detect(new VaccineEvaluationLonestar(), m);
      Set<Detection> diff = difference(cdsi, lonestar);
      Set<Detection> known = KNOWN_DIFFERENCES.getOrDefault(scenario.getKey(), Collections.emptySet());
      if (!diff.equals(known)) {
        Set<String> cdsiOnly = new TreeSet<>(), lonestarOnly = new TreeSet<>();
        diff.forEach(d -> (cdsi.contains(d) ? cdsiOnly : lonestarOnly).add(d.name()));
        unexpected.put(scenario.getKey(), "CDSi only " + cdsiOnly + ", Lonestar only " + lonestarOnly
            + (known.isEmpty() ? "" : ", known " + known));
      }
    }
    assertEquals("Unexpected CDSi/Lonestar differences: " + unexpected, Collections.emptyMap(), unexpected);
  }

  /** Each engine must give the same result when the whole history is moved by whole days. */
  @Test
  public void eachEngineIsStableAcrossWholeDayShifts() {
    for (VaccineEvaluation<?, ?> rule : new VaccineEvaluation<?, ?>[] {
        new VaccineEvaluationStepIntoCDSi(), new VaccineEvaluationLonestar(), new VaccineEvaluationLegacy()}) {
      Set<Detection> baseline = detect(rule, full().build());
      for (int days : new int[] {-1, 1, 15}) {
        assertEquals(rule.getClass().getSimpleName() + " shifted " + days + " days",
            baseline, detect(rule, full().shiftedByDays(days).build()));
      }
    }
  }
}
