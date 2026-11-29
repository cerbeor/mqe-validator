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
import org.junit.Test;

/**
 * Compares {@link VaccineEvaluationStepIntoCDSi} with {@link VaccineEvaluationLonestar} on the same
 * fixed-birth-date histories (see {@link VaccinationHistoryFixture}).
 *
 * The two engines apply different clinical rules (CDSi supporting data vs Lonestar's own schedule),
 * so some differences are expected. Each one is listed in {@link #KNOWN_DIFFERENCES} with the reason;
 * any other difference fails the test.
 */
public class VaccineEvaluationComparisonTest {

  /** Scenario name -> detections raised by only one of the two engines, and why. */
  private static final Map<String, Set<Detection>> KNOWN_DIFFERENCES = new LinkedHashMap<>();

  /*
   * Why the invalid-dose counts differ, per dose (birth 2015-01-01, full schedule):
   *
   *   HepB at 4 months   Lonestar: invalid "before valid date"   CDSi: VALID          -> engine rules
   *   IPV at 15 months   Lonestar: invalid "before valid date"   CDSi: VALID          -> engine rules
   *   HepB at 15 months  Lonestar: no dose record (series already complete), so
   *                      VaccineEvaluationLonestar's DoseInjectionTracer counts it invalid;
   *                      CDSi: EXTRANEOUS, not counted invalid                        -> our counting code
   *   DTaP at 23 and 47 months, IPV at 23 months: invalid in both (too young)        -> no difference
   *
   * Full schedule: CDSi 3 invalid doses, Lonestar 6.
   */
  static {
    Set<Detection> threeVsSix = EnumSet.of(
        Detection.VaccineEvaluationHasInvalidDoses4orMore,
        Detection.VaccineEvaluationHasInvalidDoses5orMore);
    KNOWN_DIFFERENCES.put("full schedule", threeVsSix);
    for (int days : new int[] {-1, 1, 15}) {
      KNOWN_DIFFERENCES.put("full schedule shifted " + days + " days", threeVsSix);
    }
    // HepB at 4 months (engine rules) + HepB at 15 months (tracer counting): CDSi 0, Lonestar 2
    KNOWN_DIFFERENCES.put("only cvx 08", EnumSet.of(
        Detection.VaccineEvaluationHasInvalidDoses1orMore,
        Detection.VaccineEvaluationHasInvalidDoses2orMore));
    // IPV at 15 months (engine rules): CDSi 1, Lonestar 2
    KNOWN_DIFFERENCES.put("only cvx 10", EnumSet.of(Detection.VaccineEvaluationHasInvalidDoses2orMore));
    // HepB at 15 months only (tracer counting): CDSi 0, Lonestar 1
    KNOWN_DIFFERENCES.put("random subset", EnumSet.of(Detection.VaccineEvaluationHasInvalidDoses1orMore));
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
    return s;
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
