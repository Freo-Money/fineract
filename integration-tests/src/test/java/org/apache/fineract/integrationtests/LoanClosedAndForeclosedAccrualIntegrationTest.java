/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.integrationtests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.apache.fineract.client.models.GetLoansLoanIdRepaymentPeriod;
import org.apache.fineract.client.models.GetLoansLoanIdResponse;
import org.apache.fineract.client.models.GetLoansLoanIdTransactions;
import org.apache.fineract.client.models.PostLoansLoanIdTransactionsRequest;
import org.apache.fineract.client.models.PutGlobalConfigurationsRequest;
import org.apache.fineract.infrastructure.configuration.api.GlobalConfigurationConstants;
import org.apache.fineract.integrationtests.common.ClientHelper;
import org.apache.fineract.integrationtests.common.Utils;
import org.junit.jupiter.api.Test;

/**
 * Periodic accrual of loans that leave the active state: a foreclosed loan is fully accrued by the foreclosure itself
 * (charges added the same day included, whatever the accrual lag), and a loan closed by repayment before its last due
 * date is accrued by the "Add Periodic Accrual Transactions For Closed Loans" job on the installment due date.
 */
public class LoanClosedAndForeclosedAccrualIntegrationTest extends BaseLoanIntegrationTest {

    private static final String CLOSED_LOANS_ACCRUAL_JOB = "ACCR_CLS";
    private static final String DISBURSEMENT_DATE = "01 January 2024";

    @Test
    public void foreclosureAccruesTheChargeAddedOnTheForeclosureDateAfterTheDailyAccrual() {
        runAt("20 March 2024", () -> {
            final Long loanId = createLoanWithFirstInstallmentsRepaid(2);
            // the accrual of the day has already run when the charge is added
            postAccrualsTillDate(loanId, "20 March 2024");
            addCharge(loanId, false, 50.0, "20 March 2024");

            foreclose(loanId, "20 March 2024");

            final GetLoansLoanIdResponse loan = loanTransactionHelper.getLoanDetails(loanId);
            assertTrue(loan.getStatus().getClosedObligationsMet());
            final List<GetLoansLoanIdTransactions> accruals = liveAccruals(loan);
            assertAmount(BigDecimal.valueOf(50.0), sum(accruals, GetLoansLoanIdTransactions::getFeeChargesPortion));
            assertAmount(loan.getSummary().getFeeChargesPaid(), sum(accruals, GetLoansLoanIdTransactions::getFeeChargesPortion));
            assertAmount(loan.getSummary().getInterestPaid(), sum(accruals, GetLoansLoanIdTransactions::getInterestPortion));
            assertTrue(accruals.stream().anyMatch(accrual -> LocalDate.of(2024, 3, 20).equals(accrual.getDate())
                    && BigDecimal.valueOf(50.0).compareTo(accrual.getFeeChargesPortion()) == 0));
            assertFalse(accruals.stream().anyMatch(accrual -> accrual.getDate().isAfter(LocalDate.of(2024, 3, 20))));
        });
    }

    @Test
    public void foreclosureOfLoanThatWasNeverAccruedKeepsOneAccrualPerInstallment() {
        runAt("20 March 2024", () -> {
            final Long loanId = createLoanWithFirstInstallmentsRepaid(2);

            foreclose(loanId, "20 March 2024");

            final GetLoansLoanIdResponse loan = loanTransactionHelper.getLoanDetails(loanId);
            assertTrue(loan.getStatus().getClosedObligationsMet());
            // nothing accrued on foreclosure is reversed again by the reprocessing that follows the payment
            assertFalse(loan.getTransactions().stream()
                    .anyMatch(transaction -> isAccrual(transaction) && Boolean.TRUE.equals(transaction.getManuallyReversed())));
            final List<GetLoansLoanIdTransactions> accruals = liveAccruals(loan);
            final List<GetLoansLoanIdRepaymentPeriod> periods = repaymentPeriods(loan);
            assertEquals(periods.size(), accruals.size());
            for (GetLoansLoanIdRepaymentPeriod period : periods) {
                // each installment is accrued on its own due date; the last one is truncated to the foreclosure date
                final BigDecimal accruedOnDueDate = sum(
                        accruals.stream().filter(accrual -> period.getDueDate().equals(accrual.getDate())).toList(),
                        GetLoansLoanIdTransactions::getInterestPortion);
                assertAmount(period.getInterestDue(), accruedOnDueDate);
            }
            assertAmount(loan.getSummary().getInterestPaid(), sum(accruals, GetLoansLoanIdTransactions::getInterestPortion));
        });
    }

    @Test
    public void loanClosedByRepaymentIsAccruedOnTheInstallmentDueDate() {
        try {
            runAt("20 April 2024", () -> {
                globalConfigurationHelper.updateGlobalConfiguration(GlobalConfigurationConstants.ACCRUE_CLOSED_LOANS_DUE_DATE_LOOKBACK_DAYS,
                        new PutGlobalConfigurationsRequest().enabled(true).value(10L));
                final Long loanId = createLoanWithFirstInstallmentsRepaid(3);
                postAccrualsTillDate(loanId, "19 April 2024");
                // the last installment (due 01 May 2024) is paid in advance: the loan closes before its last due date
                final BigDecimal outstanding = loanTransactionHelper.getLoanDetails(loanId).getSummary().getTotalOutstanding();
                addRepaymentForLoan(loanId, outstanding.doubleValue(), "20 April 2024");

                GetLoansLoanIdResponse loan = loanTransactionHelper.getLoanDetails(loanId);
                assertTrue(loan.getStatus().getClosedObligationsMet());
                final BigDecimal accruedAtClosure = sum(liveAccruals(loan), GetLoansLoanIdTransactions::getInterestPortion);
                assertTrue(accruedAtClosure.compareTo(loan.getSummary().getInterestPaid()) < 0);

                // before the due date nothing is accrued, neither by the endpoint nor by the job
                final Map<String, Object> changes = postAccrualsTillDate(loanId, "20 April 2024");
                assertEquals("no installment that is not fully accrued is due on or before the given date", changes.get("skippedReason"));
                schedulerJobHelper.executeAndAwaitJobByShortName(CLOSED_LOANS_ACCRUAL_JOB);
                loan = loanTransactionHelper.getLoanDetails(loanId);
                assertAmount(accruedAtClosure, sum(liveAccruals(loan), GetLoansLoanIdTransactions::getInterestPortion));

                // the first run after the due date accrues what is left of the installment, dated on the due date
                updateBusinessDate("02 May 2024");
                schedulerJobHelper.executeAndAwaitJobByShortName(CLOSED_LOANS_ACCRUAL_JOB);
                loan = loanTransactionHelper.getLoanDetails(loanId);
                final List<GetLoansLoanIdTransactions> accruals = liveAccruals(loan);
                assertAmount(loan.getSummary().getInterestPaid(), sum(accruals, GetLoansLoanIdTransactions::getInterestPortion));
                final BigDecimal accruedOnDueDate = sum(
                        accruals.stream().filter(accrual -> LocalDate.of(2024, 5, 1).equals(accrual.getDate())).toList(),
                        GetLoansLoanIdTransactions::getInterestPortion);
                assertAmount(loan.getSummary().getInterestPaid().subtract(accruedAtClosure), accruedOnDueDate);
                assertFalse(accruals.stream().anyMatch(accrual -> accrual.getDate().isAfter(LocalDate.of(2024, 5, 1))));
            });
        } finally {
            globalConfigurationHelper.updateGlobalConfiguration(GlobalConfigurationConstants.ACCRUE_CLOSED_LOANS_DUE_DATE_LOOKBACK_DAYS,
                    new PutGlobalConfigurationsRequest().enabled(false));
        }
    }

    /**
     * 4 monthly installments (due on the 1st of February .. May 2024), 1% interest per month, periodic accrual
     * accounting, no interest recalculation; the first installments are repaid on their due dates.
     */
    private Long createLoanWithFirstInstallmentsRepaid(final int repaidInstallments) {
        final Long clientId = ClientHelper.createClient(ClientHelper.defaultClientCreationRequest()).getClientId();
        final Long loanProductId = loanProductHelper.createLoanProduct(createOnePeriod30DaysPeriodicAccrualProduct(1.0)
                .numberOfRepayments(4).repaymentEvery(1).repaymentFrequencyType(RepaymentFrequencyType.MONTHS_L).multiDisburseLoan(false)
                .disallowExpectedDisbursements(null).allowApprovedDisbursedAmountsOverApplied(null).overAppliedCalculationType(null)
                .overAppliedNumber(null).maxTrancheCount(null).outstandingLoanBalance(null)).getResourceId();
        final Long loanId = applyAndApproveCumulativeLoan(clientId, loanProductId, DISBURSEMENT_DATE, 1200.0, 1.0, 4, null);
        disburseLoan(loanId, BigDecimal.valueOf(1200.0), DISBURSEMENT_DATE);

        final List<GetLoansLoanIdRepaymentPeriod> periods = repaymentPeriods(loanTransactionHelper.getLoanDetails(loanId));
        for (GetLoansLoanIdRepaymentPeriod period : periods.subList(0, repaidInstallments)) {
            addRepaymentForLoan(loanId, period.getTotalDueForPeriod().doubleValue(), dateTimeFormatter.format(period.getDueDate()));
        }
        return loanId;
    }

    private void foreclose(final Long loanId, final String date) {
        loanTransactionHelper.forecloseLoan(loanId,
                new PostLoansLoanIdTransactionsRequest().transactionDate(date).dateFormat(DATETIME_PATTERN).locale("en"));
    }

    // the generated client does not expose this endpoint yet
    @SuppressWarnings("removal")
    private Map<String, Object> postAccrualsTillDate(final Long loanId, final String tillDate) {
        final Map<String, Object> request = new HashMap<>();
        request.put("tillDate", tillDate);
        request.put("dateFormat", DATETIME_PATTERN);
        request.put("locale", "en");
        return Utils.performServerPost(requestSpec, responseSpec,
                "/fineract-provider/api/v1/loans/" + loanId + "/accruals/post-till-date?" + Utils.TENANT_IDENTIFIER,
                new Gson().toJson(request), "changes");
    }

    private static List<GetLoansLoanIdRepaymentPeriod> repaymentPeriods(final GetLoansLoanIdResponse loan) {
        return loan.getRepaymentSchedule().getPeriods().stream().filter(period -> period.getPeriod() != null).toList();
    }

    private static List<GetLoansLoanIdTransactions> liveAccruals(final GetLoansLoanIdResponse loan) {
        return loan.getTransactions().stream()
                .filter(transaction -> isAccrual(transaction) && !Boolean.TRUE.equals(transaction.getManuallyReversed())).toList();
    }

    private static boolean isAccrual(final GetLoansLoanIdTransactions transaction) {
        return Boolean.TRUE.equals(transaction.getType().getAccrual());
    }

    private static BigDecimal sum(final List<GetLoansLoanIdTransactions> transactions,
            final Function<GetLoansLoanIdTransactions, BigDecimal> portion) {
        return transactions.stream().map(portion).filter(amount -> amount != null).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static void assertAmount(final BigDecimal expected, final BigDecimal actual) {
        final BigDecimal expectedOrZero = expected == null ? BigDecimal.ZERO : expected;
        assertEquals(0, expectedOrZero.compareTo(actual), "expected " + expectedOrZero + " but was " + actual);
    }
}
