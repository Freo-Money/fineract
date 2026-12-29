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
package org.apache.fineract.portfolio.loanaccount.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.portfolio.delinquency.validator.LoanDelinquencyActionData;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.data.LoanChargePaidByData;
import org.apache.fineract.portfolio.loanaccount.data.LoanRefundRequestData;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetail;

public interface LoanAccountDomainService {

    LoanTransaction makeRepayment(LoanTransactionType repaymentTransactionType, Loan loan, LocalDate transactionDate,
            BigDecimal transactionAmount, PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId,
            boolean isRecoveryRepayment, String chargeRefundChargeType, boolean isAccountTransfer, HolidayDetailDTO holidayDetailDto,
            Boolean isHolidayValidationDone);

    LoanTransaction makeRefund(Long accountId, CommandProcessingResultBuilder builderResult, LocalDate transactionDate,
            BigDecimal transactionAmount, PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId);

    LoanTransaction makeDisburseTransaction(Long loanId, LocalDate transactionDate, BigDecimal transactionAmount,
            PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId, boolean isLoanToLoanTransfer);

    void reverseTransfer(LoanTransaction loanTransaction);

    LoanTransaction makeChargePayment(Loan loan, Long chargeId, LocalDate transactionDate, BigDecimal transactionAmount,
            PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId, Integer transactionType, Integer installmentNumber,
            boolean isAccountTransfer);

    LoanTransaction makeMultiChargePayment(Loan loan, List<LoanChargePaidByData> allocations, LocalDate transactionDate,
            BigDecimal totalTransactionAmount, PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId,
            boolean isAccountTransfer);

    LoanTransaction makeDisburseTransaction(Long loanId, LocalDate transactionDate, BigDecimal transactionAmount,
            PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId);

    LoanTransaction makeRefundForActiveLoan(Long accountId, CommandProcessingResultBuilder builderResult, LocalDate transactionDate,
            BigDecimal transactionAmount, PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId);

    /**
     * Refunds money out of the parked excess of a loan with excess payment parking. The refund is dated on the business
     * date, takes at most the parked amount less what installments due that day still owe, is refused while an
     * installment is overdue, and never un-pays an installment (unlike {@link #makeRefundForActiveLoan}, which refunds
     * money paid in advance on the schedule).
     */
    LoanTransaction makeRefundFromParkedExcess(Long accountId, CommandProcessingResultBuilder builderResult, LocalDate transactionDate,
            BigDecimal transactionAmount, PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId);

    void updateLoanCollateralStatus(Set<LoanCollateralManagement> loanCollateralManagementSet, boolean isReleased);

    /**
     * This method is to set a Delinquency Tag If the loan is overdue, If the loan after the repayment transaction is
     * not overdue and It has a Delinquency Tag, It is removed
     *
     * @param loan
     * @param transactionDate
     */
    void setLoanDelinquencyTag(Loan loan, LocalDate transactionDate);

    void setLoanDelinquencyTag(Loan loan, LocalDate transactionDate, List<LoanDelinquencyActionData> effectiveDelinquencyList);

    LoanTransaction makeRepayment(LoanTransactionType repaymentTransactionType, Loan loan, LocalDate transactionDate,
            BigDecimal transactionAmount, PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId,
            boolean isRecoveryRepayment, String chargeRefundChargeType, boolean isAccountTransfer, HolidayDetailDTO holidayDetailDto,
            Boolean isHolidayValidationDone, boolean isLoanToLoanTransfer);

    LoanTransaction foreCloseLoan(Loan loan, LocalDate foreClourseDate, String noteText, ExternalId externalId,
            Map<Long, BigDecimal> foreclosureChargePercentageMap, Map<String, Object> changes, BigDecimal expectedForeclosureAmount);

    /**
     * Disables all standing instructions linked to a closed loan
     *
     * @param loan
     *            {@link Loan} object
     */
    void disableStandingInstructionsLinkedToClosedLoan(Loan loan);

    LoanTransaction creditBalanceRefund(Loan loan, LocalDate transactionDate, BigDecimal transactionAmount, String noteText,
            ExternalId externalId, PaymentDetail paymentDetail);

    Pair<LoanTransaction, LoanTransaction> makeRefund(Loan loan, ScheduleGeneratorDTO scheduleGeneratorDTO,
            LoanTransactionType loanTransactionType, LocalDate transactionDate, BigDecimal transactionAmount, PaymentDetail paymentDetail,
            ExternalId txnExternalId, Boolean interestRefundCalculationOverride);

    void updateAndSavePostDatedChecksForIndividualAccount(Loan loan, LoanTransaction transaction);

    LoanTransaction applyInterestRefund(Loan loan, LoanRefundRequestData loanRefundRequest);

    void updateAndSaveLoanCollateralTransactionsForIndividualAccounts(Loan loan, LoanTransaction transaction);

    LoanTransaction createManualInterestRefundWithAmount(Loan loan, LoanTransaction targetTransaction, BigDecimal amount,
            PaymentDetail paymentDetail, ExternalId txnExternalId);

    void createAndSaveLoanScheduleArchive(Loan loan);

    /**
     * Settles, from the parked excess pool, everything due on or before {@code settleDate} with
     * REPAYMENT_FROM_EXCESS_AMOUNT transactions dated {@code settleDate}. When no installment is open beyond those due,
     * the whole pool is drawn so the surplus becomes overpayment in the same transaction. Used by the nightly job and
     * after back-dated postings, so both size the sweep the same way.
     */
    void sweepParkedExcessDueOn(Loan loan, LocalDate settleDate, String note);

    /**
     * For a parking loan holding a pool, sweeps each installment due date from {@code fromDate} (inclusive) up to the
     * business date, dated on that due date, so money that reached the pool in time pays the installment on time. With
     * {@code reconcilePenalties} (after a back-dated repayment) the overdue penalties are reconciled to each due date
     * first, so penalties levied after it are removed. Due dates before the latest user transaction are left to the
     * nightly job's business-date sweep, unless {@code reconcilePenalties} is set and the tenant allows back-dating
     * ({@code enforce-loan-transaction-not-before-last-user-transaction} disabled); even then a due date before a later
     * charge refund is left.
     */
    void settleParkedExcessForDueDatesFrom(Loan loan, LocalDate fromDate, boolean reconcilePenalties);

    /**
     * The parking steps that follow a repayment once it is saved, for a new repayment and for the replacement of an
     * adjusted one alike. A repayment dated before the business date parks on its own date, so the due dates that have
     * passed since are swept on their dates (see {@link #settleParkedExcessForDueDatesFrom}); then, when the loan is
     * fully paid while money is still parked, that money is reclassified to overpayment. Nothing is done on a loan
     * without parking.
     */
    void settleParkedExcessAfterRepayment(Loan loan, LoanTransaction repaymentTransaction, HolidayDetailDTO holidayDetailDto);

    /**
     * For the nightly job: sweeps each due date the job missed (an open installment due before {@code businessDate} and
     * after the loan's latest sweep), dated on that due date, reconciling the overdue penalties to it first when one
     * dated after it is active. Nothing is done for an NPA loan, when the penalty reconcile is disabled, or for a due
     * date a sweep may not be dated on; the job's run-date sweep settles what is left. A date rule that refuses the
     * sweep (e.g. a closed accounting period) surfaces as a platform domain rule exception.
     */
    void settleMissedParkedExcessDueDates(Loan loan, LocalDate businessDate);

    /**
     * After a refund of parked excess is undone: sweeps each installment due date after {@code refundDate} up to the
     * business date, dated on that due date, so the installments that fell due while the money was out are paid as if
     * it had never left. The same due dates as {@link #settleParkedExcessForDueDatesFrom} takes after a back-dated
     * repayment, with two differences. A due date before the business date is swept only where the penalties levied for
     * its lateness can be removed: not on an NPA loan and not with the penalty reconcile disabled, as in
     * {@link #settleMissedParkedExcessDueDates}; such a due date is settled by the nightly job on its run date. And the
     * penalties are reconciled to a due date only when one dated after it is active, as the reconcile also reverses the
     * accruals dated after that due date.
     * <p>
     * A due date is settled only while an installment due on or before it is open. Where a later payment has paid the
     * installment in the meantime, it stays paid on that payment's date and the penalties levied for its lateness stay:
     * nothing is left for a sweep dated on the due date to pay.
     */
    void settleParkedExcessDueDatesAfterRefundUndo(Loan loan, LocalDate refundDate);
}
