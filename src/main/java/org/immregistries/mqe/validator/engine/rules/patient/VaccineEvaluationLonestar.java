package org.immregistries.mqe.validator.engine.rules.patient;

import java.util.*;

import org.immregistries.lonestar.ForecastManagerSingleton;
import org.immregistries.lonestar.core.ImmunizationForecastDataBean;
import org.immregistries.lonestar.core.ImmunizationInterface;
import org.immregistries.lonestar.core.Trace;
import org.immregistries.lonestar.core.VaccinationDoseDataBean;
import org.immregistries.lonestar.core.api.impl.ForecastHandlerCore;
import org.immregistries.mqe.validator.engine.rules.ValidationRuleEntry;
import org.immregistries.mqe.vxu.TargetType;
import org.joda.time.DateTime;


// Not selected by default, see RulePairBuilder.useVaccineEvaluation / MessageValidator.useVaccineEvaluation
@ValidationRuleEntry(TargetType.Patient)
public class VaccineEvaluationLonestar extends VaccineEvaluationLegacy {

    public VaccineEvaluationLonestar() {
        super();
    }

    @Override
    protected VaccineEvaluation.CountEvalMapAndInvalidDoseCount executeForecasterGetCountEvalMapAndInvalidDoseCount(VaccineEvaluationLonestar.ForecastInput forecastInput, List<ImmunizationForecastDataBean> resultList, DateTime birthDate) throws Exception {
        ForecastHandlerCore forecastHandlerCore = ForecastManagerSingleton.getForecastManagerSingleton().getForecastHandlerCore();
        Map<String, List<Trace>> traceMap = new HashMap<String, List<Trace>>();
        forecastHandlerCore.forecast(forecastInput.doseList, forecastInput.patient,
                forecastInput.imms, forecastInput.forecastDate, traceMap, resultList,
                forecastInput.forecastOptions);
        HashMap<Integer, Map<String, Integer>> countEvalMapList = new HashMap<>();
        for (int i = 0; i < MONTHS.length; i++) {
            Map<String, Integer> countEvalMap = new HashMap<>();
            countEvalMapList.put(MONTHS[i], countEvalMap);
        }

        // An injection is invalid only when a dose Lonestar marked STATUS_INVALID traces back to it and
        // no dose with another status does (a combination vaccine can be invalid for one antigen and
        // valid for another). Injections Lonestar reports no dose for (e.g. extra doses given after a
        // series is complete) are not invalid, like EXTRANEOUS doses in CDSi.
        List<ImmunizationInterface> tracedInvalid = new ArrayList<>();
        List<ImmunizationInterface> tracedNotInvalid = new ArrayList<>();
        for (VaccinationDoseDataBean dose : forecastInput.doseList) {
            List<ImmunizationInterface> traced = DoseInjectionTracer.trace(dose, forecastInput.imms);
            if (dose.getStatusCode().equals(VaccinationDoseDataBean.STATUS_INVALID)) {
                tracedInvalid.addAll(traced);
                // System.out.println("=== Lonestar invalid dose ===");
                // printAllFields(dose);
            } else {
                tracedNotInvalid.addAll(traced);
            }
            if (dose.getStatusCode().equals(VaccinationDoseDataBean.STATUS_VALID)) {
                DateTime adminDate = new DateTime(dose.getAdminDate());
                for (int i = 0; i < MONTHS.length; i++) {
                    Integer month = MONTHS[i];
                    DateTime age = birthDate.plusMonths(month);
                    Map<String, Integer> countEvalMap = countEvalMapList.get(month);
                    if (month == 0 || adminDate.isBefore(age)) {
                        Integer count = countEvalMap.getOrDefault(dose.getForecastCode(), 0);
                        countEvalMap.put(dose.getForecastCode(), count + 1);
                    }
                }
            }
        }

        List<ImmunizationInterface> invalidInjections = new ArrayList<>();
        for (ImmunizationInterface ii : forecastInput.imms) {
            if (tracedInvalid.contains(ii) && !tracedNotInvalid.contains(ii)) {
                invalidInjections.add(ii);
                // System.out.println("==== Lonestar Invalid Dose =====");
                // printAllFields(ii);
            }
        }
        int invalidDoseCount = invalidInjections.size();
        CountEvalMapAndInvalidDoseCount result = new CountEvalMapAndInvalidDoseCount(invalidDoseCount, countEvalMapList);
        // printSummary("Lonestar", forecastInput.imms.size(), (forecastInput.imms.size() - invalidDoseCount), invalidDoseCount);
        return result;
    }

}
