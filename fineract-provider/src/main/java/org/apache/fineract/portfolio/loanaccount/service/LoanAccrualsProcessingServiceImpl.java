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
package org.apache.fineract.portfolio.loanaccount.service;

import static org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleProcessingWrapper.fetchFirstNormalInstallmentNumber;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleProcessingWrapper.isAfterPeriod;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleProcessingWrapper.isBeforePeriod;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleProcessingWrapper.isInPeriod;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction.accrualAdjustment;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction.accrueTransaction;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType.ACCRUAL;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType.ACCRUAL_ADJUSTMENT;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType.ACCRUAL_SUSPENSE;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType.ACCRUAL_SUSPENSE_REVERSE;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType.ACCRUAL_WRITEOFF;
import static org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType.INCOME_POSTING;
import static org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.accounting.common.AccountingRuleType;
import org.apache.fineract.infrastructure.configuration.api.GlobalConfigurationConstants;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.config.TaskExecutorConstant;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.domain.FineractContext;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.core.service.MathUtil;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanAccrualAdjustmentTransactionBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanAccrualTransactionCreatedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.infrastructure.jobs.exception.JobExecutionException;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.portfolio.loanaccount.data.AccrualBalances;
import org.apache.fineract.portfolio.loanaccount.data.AccrualChargeData;
import org.apache.fineract.portfolio.loanaccount.data.AccrualPeriodData;
import org.apache.fineract.portfolio.loanaccount.data.AccrualPeriodsData;
import org.apache.fineract.portfolio.loanaccount.data.CumulativeIncomeFromIncomePosting;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidBy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidByRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanInstallmentCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanInterestRecalcualtionAdditionalDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanInterestRecalculationDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionComparator;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionToRepaymentScheduleMapping;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.exception.LoanNotFoundException;
import org.apache.fineract.portfolio.loanaccount.helper.ForeclosureChargeHelper;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleGenerator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleGeneratorFactory;
import org.apache.fineract.portfolio.loanproduct.domain.InterestRecalculationCompoundingMethod;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.lang.NonNull;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionCallbackWithoutResult;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Component
@RequiredArgsConstructor
public class LoanAccrualsProcessingServiceImpl implements LoanAccrualsProcessingService {

    private static final Set<LoanTransactionType> ACCRUAL_TYPES = Set.of(ACCRUAL, ACCRUAL_ADJUSTMENT, ACCRUAL_SUSPENSE,
            ACCRUAL_SUSPENSE_REVERSE, ACCRUAL_WRITEOFF);
    /**
     * Accrual types reversed by the after-maturity clean-up. ACCRUAL_SUSPENSE mirrors an ACCRUAL one-to-one and follows
     * it; ACCRUAL_SUSPENSE_REVERSE and ACCRUAL_WRITEOFF are dated by the payment / waiver that caused them and may
     * legitimately be after the last due date.
     */
    private static final Set<LoanTransactionType> RECEIVABLE_ACCRUAL_TYPES = Set.of(ACCRUAL, ACCRUAL_ADJUSTMENT, ACCRUAL_SUSPENSE);

    private static final String ACCRUAL_ON_CHARGE_SUBMITTED_ON_DATE = "submitted-date";
    private static final String CLOSED_LOAN_ACCRUAL_NEEDS_DUE_DATE_CHARGE_ACCRUAL = "accrual on closed loans requires global configuration "
            + GlobalConfigurationConstants.CHARGE_ACCRUAL_DATE + " to be due-date, it is " + ACCRUAL_ON_CHARGE_SUBMITTED_ON_DATE;
    private final ExternalIdFactory externalIdFactory;
    private final BusinessEventNotifierService businessEventNotifierService;
    private final ConfigurationDomainService configurationDomainService;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanTransactionRepository loanTransactionRepository;
    private final LoanScheduleGeneratorFactory loanScheduleFactory;

    @Qualifier(TaskExecutorConstant.CONFIGURABLE_TASK_EXECUTOR_BEAN_NAME)
    private final ThreadPoolTaskExecutor taskExecutor;
    private final TransactionTemplate transactionTemplate;
    private final LoanChargeService loanChargeService;
    private final LoanBalanceService loanBalanceService;
    private final LoanChargePaidByRepository loanChargePaidByRepository;
    private final LoanJournalEntryPoster journalEntryPoster;
    private final ForeclosureChargeHelper foreclosureChargeHelper;

    /**
     * method adds accrual for batch job "Add Periodic Accrual Transactions" and add accruals api for Loan
     */
    @Override
    public void addPeriodicAccruals(@NonNull LocalDate tillDate) throws JobExecutionException {
        List<Loan> loans = loanRepositoryWrapper.findLoansForPeriodicAccrual(AccountingRuleType.ACCRUAL_PERIODIC, tillDate,
                !isChargeOnDueDate());
        List<Throwable> errors = new ArrayList<>();

        for (Loan loan : loans) {
            final Long loanId = loan.getId();
            executeInIsolatedTransaction(() -> {
                Loan loanInTx = loanRepositoryWrapper.findOneWithNotFoundDetection(loanId);
                addPeriodicAccruals(tillDate, loanInTx);
            }, e -> log.error("Failed to add accrual for loan {}", loanId, e), errors);
        }

        if (!errors.isEmpty()) {
            throw new JobExecutionException(errors);
        }
    }

    /**
     * method adds accrual for Loan COB business step
     */
    @Override
    @Transactional
    public void addPeriodicAccruals(@NonNull final LocalDate tillDate, @NonNull final Loan loan) {
        if (loan.isClosed() || loan.getStatus().isOverpaid()) {
            return;
        }
        final boolean chargeOnDueDate = isChargeOnDueDate();
        addAccruals(loan, tillDate, true, false, true, chargeOnDueDate);
    }

    @Override
    @Transactional
    public Map<String, Object> addPeriodicAccrualsForLoanId(@NonNull final Long loanId, @NonNull final LocalDate tillDate) {
        final Loan loan = loanRepositoryWrapper.findOneWithNotFoundDetection(loanId);
        final LocalDate accruedTillBefore = loan.getAccruedTill();
        final boolean closedByRepayment = isClosedByRepayment(loan);
        String skippedReason = accrualNotApplicableReason(loan);
        if (skippedReason == null) {
            if (!closedByRepayment) {
                addPeriodicAccruals(tillDate, loan);
            } else if (configurationDomainService.retrieveAccrueClosedLoansDueDateLookbackDays() == null) {
                skippedReason = "accrual on closed loans is disabled (global configuration "
                        + GlobalConfigurationConstants.ACCRUE_CLOSED_LOANS_DUE_DATE_LOOKBACK_DAYS + ")";
            } else {
                final long[] transactionsBefore = transactionCounts(loan);
                skippedReason = addAccrualsForClosedLoan(tillDate, loan, isChargeOnDueDate());
                if (skippedReason == null && Arrays.equals(transactionCounts(loan), transactionsBefore)) {
                    skippedReason = "no installment that is not fully accrued is due on or before the given date";
                }
            }
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (skippedReason != null) {
            changes.put("skippedReason", skippedReason);
        }
        changes.put("loanStatus", loan.getStatus().name());
        changes.put("closedLoan", closedByRepayment);
        changes.put("accruedTillBefore", accruedTillBefore);
        changes.put("accruedTillAfter", loan.getAccruedTill());
        return changes;
    }

    /**
     * method adds accrual for batch job "Add Periodic Accrual Transactions For Closed Loans"
     */
    @Override
    public void addPeriodicAccrualsForClosedLoans(@NonNull final LocalDate tillDate) throws JobExecutionException {
        final Long lookbackDays = configurationDomainService.retrieveAccrueClosedLoansDueDateLookbackDays();
        if (lookbackDays == null) {
            log.warn("Skipping accruals for closed loans: configuration {} is disabled or has no value",
                    GlobalConfigurationConstants.ACCRUE_CLOSED_LOANS_DUE_DATE_LOOKBACK_DAYS);
            return;
        }
        final boolean chargeOnDueDate = isChargeOnDueDate();
        if (!chargeOnDueDate) {
            log.warn("Skipping accruals for closed loans: {}", CLOSED_LOAN_ACCRUAL_NEEDS_DUE_DATE_CHARGE_ACCRUAL);
            return;
        }
        // installments that fell due inside this window are accrued: the due date itself plus the days for missed runs
        final LocalDate dueFrom = tillDate.minusDays(Math.max(0L, lookbackDays));
        final List<Long> loanIds = loanRepositoryWrapper.findClosedLoanIdsForPeriodicAccrual(AccountingRuleType.ACCRUAL_PERIODIC, tillDate,
                dueFrom);
        final List<Throwable> errors = new ArrayList<>();
        for (Long loanId : loanIds) {
            executeInIsolatedTransaction(() -> {
                Loan loanInTx = loanRepositoryWrapper.findOneWithNotFoundDetection(loanId);
                final String skippedReason = addAccrualsForClosedLoan(tillDate, loanInTx, chargeOnDueDate);
                if (skippedReason != null) {
                    log.debug("Skipping accruals for closed loan {}: {}", loanId, skippedReason);
                }
            }, e -> log.error("Failed to add accrual for closed loan {}", loanId, e), errors);
        }
        if (!errors.isEmpty()) {
            throw new JobExecutionException(errors);
        }
    }

    /**
     * method adds accrual for a loan closed / overpaid by repayment: what is left of an installment is accrued in full
     * once its due date has arrived, dated on that due date, as "Add Accrual Transactions" does for active loans.
     * Requires the charge accrual date configuration to be due-date: with submitted-date
     * {@link #getInstallmentsToAccrue} returns the installments not yet due as well, and on a closed loan each of them
     * would be accrued in full at once, dated tillDate. Progressive schedule loans are not handled, as in
     * {@link #processAccrualsOnLoanForeClosure}: their accrual is merged and dated tillDate, not on each due date.
     *
     * @return why the loan was not accrued, null when the accrual ran (which may still post nothing)
     */
    private String addAccrualsForClosedLoan(@NonNull final LocalDate tillDate, @NonNull final Loan loan, final boolean chargeOnDueDate) {
        if (!isClosedByRepayment(loan)) {
            return "loan is not closed or overpaid by repayment";
        }
        if (!chargeOnDueDate) {
            return CLOSED_LOAN_ACCRUAL_NEEDS_DUE_DATE_CHARGE_ACCRUAL;
        }
        if (isProgressiveAccrual(loan)) {
            return "accrual on closed loans is not supported for progressive schedule loans";
        }
        addAccruals(loan, tillDate, false, false, true, chargeOnDueDate);
        return null;
    }

    /**
     * @return {all transactions, live transactions} of the loan: a posted accrual raises both, a reversal
     *         (after-maturity clean-up) lowers the second, so an unchanged pair means the accrual run changed nothing
     */
    private static long[] transactionCounts(@NonNull final Loan loan) {
        final List<LoanTransaction> transactions = loan.getLoanTransactions();
        return new long[] { transactions.size(), transactions.stream().filter(t -> !t.isReversed()).count() };
    }

    /**
     * CLOSED_OBLIGATIONS_MET or OVERPAID by repayment; NPA and foreclosed loans are excluded
     */
    private static boolean isClosedByRepayment(@NonNull final Loan loan) {
        final LoanStatus status = loan.getStatus();
        return status != null && (status.isClosedObligationsMet() || status.isOverpaid()) && !loan.isNpa() && !loan.isForeclosure();
    }

    /**
     * @return why the loan cannot be accrued on request, null when it can (active, or closed / overpaid by repayment)
     */
    private static String accrualNotApplicableReason(@NonNull final Loan loan) {
        if (!loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            return "loan product does not use periodic accrual accounting";
        }
        if (loan.isChargedOff()) {
            return "loan is charged off";
        }
        if (loan.isContractTermination()) {
            return "loan contract is terminated";
        }
        final LoanStatus status = loan.getStatus();
        if (status != null && (status.isClosedObligationsMet() || status.isOverpaid())) {
            if (loan.isNpa()) {
                return "loan is closed and marked as NPA";
            }
            return loan.isForeclosure() ? "loan was foreclosed" : null;
        }
        return loan.isOpen() ? null : "loan is not active";
    }

    /**
     * method adds accrual for batch job "Add Accrual Transactions"
     */
    @Override
    @Transactional
    public void addAccruals(@NonNull LocalDate tillDate) throws JobExecutionException {
        final boolean chargeOnDueDate = isChargeOnDueDate();
        List<Loan> loans = loanRepositoryWrapper.findLoansForAddAccrual(AccountingRuleType.ACCRUAL_PERIODIC, tillDate, !chargeOnDueDate);

        List<Future<?>> loanTasks = new ArrayList<>();

        FineractContext context = ThreadLocalContextUtil.getContext();

        loans.forEach(outerLoan -> {
            loanTasks.add(taskExecutor.submit(() -> {
                try {
                    ThreadLocalContextUtil.init(context);
                    transactionTemplate.executeWithoutResult(status -> {
                        Loan loan = loanRepositoryWrapper.findOneWithNotFoundDetection(outerLoan.getId());
                        try {
                            log.debug("Adding accruals for loan '{}'", loan.getId());
                            addAccruals(loan, tillDate, false, false, true, chargeOnDueDate);
                            log.debug("Successfully processed loan: '{}' for accrual entries", loan.getId());
                        } catch (Exception e) {
                            log.error("Failed to add accrual for loan {}", loan.getId(), e);
                            throw new RuntimeException("Failed to add accrual for loan " + loan.getId(), e);
                        }
                    });
                } finally {
                    ThreadLocalContextUtil.reset();
                }
            }));
        });

        List<Throwable> errors = new ArrayList<>();
        for (Future<?> task : loanTasks) {
            try {
                task.get();
            } catch (Exception e) {
                errors.add(e);
            }
        }
        if (!errors.isEmpty()) {
            throw new JobExecutionException(errors);
        }
    }

    /**
     * method updates accrual derived fields on installments and reverse the unprocessed transactions for loan
     * reschedule
     */
    @Override
    public void reprocessExistingAccruals(@NonNull final Loan loan, final boolean addEvent) {
        List<LoanTransaction> accrualTransactions = retrieveListOfAccrualTransactions(loan);
        if (!accrualTransactions.isEmpty()) {
            if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
                reprocessPeriodicAccruals(loan, accrualTransactions, addEvent);
            } else if (loan.isUpfrontAccrualAccountingEnabledOnLoanProduct()) {
                reprocessNonPeriodicAccruals(loan, accrualTransactions, addEvent);
            }
        }
    }

    /**
     * method calculates accruals for loan with interest recalculation on loan schedule when interest is recalculated
     */
    @Override
    @Transactional
    public void processAccrualsOnInterestRecalculation(@NonNull Loan loan, boolean isInterestRecalculationEnabled, boolean addJournal) {
        if (isProgressiveAccrual(loan)) {
            return;
        }
        // Skip processing if loan is already closed or overpaid
        if (loan.isClosed() || loan.getStatus().isOverpaid()) {
            return;
        }
        LocalDate accruedTill = loan.getAccruedTill();
        if (!isInterestRecalculationEnabled || accruedTill == null) {
            return;
        }
        try {
            final boolean chargeOnDueDate = isChargeOnDueDate();
            addAccruals(loan, accruedTill, true, false, addJournal, chargeOnDueDate);
        } catch (Exception e) {
            String globalisationMessageCode = "error.msg.accrual.exception";
            throw new GeneralPlatformDomainRuleException(globalisationMessageCode, e.getMessage(), e);
        }
    }

    @Transactional
    @Override
    public void addIncomePostingAndAccruals(Long loanId) throws LoanNotFoundException {
        if (loanId == null) {
            return;
        }
        Loan loan = this.loanRepositoryWrapper.findOneWithNotFoundDetection(loanId, true);
        if (isProgressiveAccrual(loan)) {
            return;
        }
        processIncomePostingAndAccruals(loan, true);
        this.loanRepositoryWrapper.saveAndFlush(loan);
    }

    /**
     * method calculates accruals for loan with interest recalculation and compounding to be posted as income
     */
    @Override
    public void processIncomePostingAndAccruals(@NonNull final Loan loan, final boolean addEvent) {
        if (isProgressiveAccrual(loan)) {
            return;
        }
        // Skip processing if loan is already closed or overpaid
        if (loan.isClosed() || loan.getStatus().isOverpaid()) {
            return;
        }
        final LoanInterestRecalculationDetails recalculationDetails = loan.getLoanInterestRecalculationDetails();
        if (recalculationDetails == null || !recalculationDetails.isCompoundingToBePostedAsTransaction()) {
            return;
        }
        LocalDate lastCompoundingDate = loan.getDisbursementDate();
        final List<LoanInterestRecalcualtionAdditionalDetails> compoundingDetails = extractInterestRecalculationAdditionalDetails(loan);
        for (LoanInterestRecalcualtionAdditionalDetails compoundingDetail : compoundingDetails) {
            if (!DateUtils.isBeforeBusinessDate(compoundingDetail.getEffectiveDate())) {
                break;
            }

            addUpdateIncomeAndAccrualTransaction(loan, compoundingDetail, lastCompoundingDate, addEvent);
            lastCompoundingDate = compoundingDetail.getEffectiveDate();
        }
        final List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        final LoanRepaymentScheduleInstallment lastInstallment = LoanRepaymentScheduleInstallment
                .getLastNonDownPaymentInstallment(installments);

        reverseTransactionsAfter(loan, Set.of(ACCRUAL, ACCRUAL_ADJUSTMENT, INCOME_POSTING), lastInstallment.getDueDate(), addEvent);
    }

    /**
     * method calculates accruals for loan on loan closure
     */
    @Override
    public void processAccrualsOnLoanClosure(@NonNull final Loan loan, final boolean addJournal) {
        // For NPA loans with periodic accrual accounting, skip creating new accruals on closure via repayment
        // because ACCRUAL_SUSPENSE_REVERSE is already handled during repayment processing
        // For non-NPA loans, we still need to create final accruals on closure
        if (loan.isNpa() && loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            return;
        }
        // check and process accruals for loan WITHOUT interest recalculation details and compounding posted as income
        final boolean chargeOnDueDate = isChargeOnDueDate();
        addAccruals(loan, loan.getLastLoanRepaymentScheduleInstallment().getDueDate(), false, true, addJournal, chargeOnDueDate);
        if (isProgressiveAccrual(loan)) {
            return;
        }
        // check and process accruals for loan WITH interest recalculation details and compounding posted as income
        processIncomeAndAccrualTransactionOnLoanClosure(loan);
    }

    /**
     * method calculates accruals for loan on loan fore closure. Runs on the schedule truncated to the foreclosure date:
     * the installment accrued amounts are first rebuilt from the existing accrual transactions (the truncated last
     * installment is a new object and accruals dated after a backdated foreclosure are reversed), then the periodic
     * accrual up to the foreclosure date accrues, installment by installment, the remaining interest and every charge
     * due till then (charges added the same day, foreclosure charges). Each accrual is dated inside its own period, so
     * the reprocess after the payment keeps it.
     */
    @Override
    @Transactional
    public void processAccrualsOnLoanForeClosure(@NonNull final Loan loan, @NonNull final LocalDate foreClosureDate) {
        if (!loan.isPeriodicAccrualAccountingEnabledOnLoanProduct() || loan.isChargedOff() || loan.isContractTermination()) {
            return;
        }
        // TODO implement progressive accrual case
        if (isProgressiveAccrual(loan)) {
            return;
        }
        final LoanInterestRecalculationDetails recalculationDetails = loan.getLoanInterestRecalculationDetails();
        if (recalculationDetails != null && recalculationDetails.isCompoundingToBePostedAsTransaction()) {
            return;
        }
        // accrued till the foreclosure date from here on: also keeps the reprocess from treating the accrual dated on
        // the previous accruedTill as a mid-period one to re-create
        loan.setAccruedTill(foreClosureDate);
        reprocessExistingAccruals(loan, true);
        addAccruals(loan, foreClosureDate, true, false, true, isChargeOnDueDate());
        loanRepositoryWrapper.save(loan);
    }

    // PeriodicAccruals

    private void addAccruals(@NonNull final Loan loan, @NonNull LocalDate tillDate, final boolean periodic, final boolean isFinal,
            final boolean addJournal, final boolean chargeOnDueDate) {
        // For non-final accruals: only process if loan is open or closed by repayment (see addAccrualsForClosedLoan)
        // For final accruals: skip if loan is already closed/overpaid (prevents duplicate accruals after repayment
        // closure)
        // Exception: processIncomeAndAccrualTransactionOnLoanClosure handles non-NPA closed loans separately
        if ((!isFinal && !loan.isOpen() && !isClosedByRepayment(loan)) || loan.isChargedOff()
                || !loan.isPeriodicAccrualAccountingEnabledOnLoanProduct() || loan.isContractTermination()) {
            return;
        }
        // Additional check for final accruals: skip if loan is closed/overpaid (to prevent duplicates after repayment)
        // This prevents creating accruals when processAccrualsOnLoanClosure is called after loan is already closed via
        // repayment
        if (isFinal && (loan.isClosed() || loan.getStatus().isOverpaid())) {
            return;
        }

        final LoanInterestRecalculationDetails recalculationDetails = loan.getLoanInterestRecalculationDetails();
        if (recalculationDetails != null && recalculationDetails.isCompoundingToBePostedAsTransaction()) {
            return;
        }

        final LocalDate lastDueDate = loan.getLastLoanRepaymentScheduleInstallment().getDueDate();
        reverseTransactionsAfter(loan, RECEIVABLE_ACCRUAL_TYPES, lastDueDate, addJournal);
        ensureAccrualTransactionMappings(loan, chargeOnDueDate);
        if (DateUtils.isAfter(tillDate, lastDueDate)) {
            tillDate = lastDueDate;
        }

        final boolean progressiveAccrual = isProgressiveAccrual(loan);
        final LocalDate accruedTill = loan.getAccruedTill();
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final LocalDate accrualDate = isFinal
                ? (progressiveAccrual ? (DateUtils.isBefore(lastDueDate, businessDate) ? lastDueDate : businessDate)
                        : getFinalAccrualTransactionDate(loan))
                : tillDate;
        if (progressiveAccrual && accruedTill != null && !DateUtils.isAfter(tillDate, accruedTill)) {
            if (isFinal) {
                reverseTransactionsAfter(loan, RECEIVABLE_ACCRUAL_TYPES, accrualDate, addJournal);
            } else if (loanTransactionRepository.existsNonReversedByLoanAndTypesAndOnOrAfterDate(loan, RECEIVABLE_ACCRUAL_TYPES,
                    accrualDate) && hasNoActiveChargeOnDate(loan, accrualDate)) {
                return;
            }
        }

        final AccrualPeriodsData accrualPeriods = calculateAccrualAmounts(loan, tillDate, periodic, isFinal, chargeOnDueDate);
        final boolean mergeTransactions = isFinal || progressiveAccrual;
        final MonetaryCurrency currency = loan.getLoanProductRelatedDetail().getCurrency();
        List<LoanTransaction> accrualTransactions = new ArrayList<>();
        Money totalInterestPortion = null;
        LoanTransaction mergeAccrualTransaction = null;
        LoanTransaction mergeAdjustTransaction = null;
        for (AccrualPeriodData period : accrualPeriods.getPeriods()) {
            final Money interestAccruable = MathUtil.nullToZero(period.getInterestAccruable(), currency);
            final Money interestPortion = MathUtil.minus(interestAccruable, period.getInterestAccrued());
            final Money feeAccruable = MathUtil.nullToZero(period.getFeeAccruable(), currency);
            final Money feePortion = MathUtil.minus(feeAccruable, period.getFeeAccrued());
            final Money penaltyAccruable = MathUtil.nullToZero(period.getPenaltyAccruable(), currency);
            final Money penaltyPortion = MathUtil.minus(penaltyAccruable, period.getPenaltyAccrued());
            if (MathUtil.isEmpty(interestPortion) && MathUtil.isEmpty(feePortion) && MathUtil.isEmpty(penaltyPortion)) {
                continue;
            }
            if (mergeTransactions) {
                totalInterestPortion = MathUtil.plus(totalInterestPortion, interestPortion);
                if (progressiveAccrual) {
                    final Money feeAdjustmentPortion = MathUtil.negate(feePortion);
                    final Money penaltyAdjustmentPortion = MathUtil.negate(penaltyPortion);
                    mergeAdjustTransaction = createOrMergeAccrualTransaction(loan, mergeAdjustTransaction, accrualDate, period,
                            accrualTransactions, null, feeAdjustmentPortion, penaltyAdjustmentPortion, true);
                }
                mergeAccrualTransaction = createOrMergeAccrualTransaction(loan, mergeAccrualTransaction, accrualDate, period,
                        accrualTransactions, null, feePortion, penaltyPortion, false);
            } else {
                final LocalDate dueDate = period.getDueDate();
                if (!isFinal && DateUtils.isAfter(dueDate, tillDate) && DateUtils.isBefore(tillDate, accruedTill)) {
                    continue;
                }
                final LocalDate periodAccrualDate = DateUtils.isBefore(dueDate, accrualDate) ? dueDate : accrualDate;
                final LoanTransaction accrualTransaction = addAccrualTransaction(loan, periodAccrualDate, period, interestPortion,
                        feePortion, penaltyPortion, false);
                if (accrualTransaction != null) {
                    accrualTransactions.add(accrualTransaction);
                }
            }
            final LoanRepaymentScheduleInstallment installment = loan.fetchRepaymentScheduleInstallment(period.getInstallmentNumber());
            installment.updateAccrualPortion(interestAccruable, feeAccruable, penaltyAccruable);
        }
        if (mergeTransactions && !MathUtil.isEmpty(totalInterestPortion)) {
            if (progressiveAccrual) {
                final Money interestAdjustmentPortion = MathUtil.negate(totalInterestPortion);
                createOrMergeAccrualTransaction(loan, mergeAdjustTransaction, accrualDate, null, accrualTransactions,
                        interestAdjustmentPortion, null, null, true);
            }
            createOrMergeAccrualTransaction(loan, mergeAccrualTransaction, accrualDate, null, accrualTransactions, totalInterestPortion,
                    null, null, false);
        }
        if (accrualTransactions.isEmpty()) {
            return;
        }

        if (!isFinal || progressiveAccrual) {
            loan.setAccruedTill(isFinal ? accrualDate : tillDate);
            this.loanRepositoryWrapper.save(loan);
        }

        accrualTransactions = loanTransactionRepository.saveAll(accrualTransactions);
        loanTransactionRepository.flush();

        if (addJournal) {
            for (LoanTransaction accrualTransaction : accrualTransactions) {
                final LoanTransactionBusinessEvent businessEvent = accrualTransaction.isAccrual()
                        ? new LoanAccrualTransactionCreatedBusinessEvent(accrualTransaction)
                        : new LoanAccrualAdjustmentTransactionBusinessEvent(accrualTransaction);
                businessEventNotifierService.notifyPostBusinessEvent(businessEvent);
                // Create journal entries immediately for this transaction
                journalEntryPoster.postJournalEntriesForLoanTransaction(accrualTransaction, false, false);
            }
        }
    }

    private boolean hasNoActiveChargeOnDate(Loan loan, LocalDate accrualDate) {
        return loan.getLoanCharges(t -> t.isActive() && DateUtils.isEqual(t.getDueDate(), accrualDate)).isEmpty();
    }

    private AccrualPeriodsData calculateAccrualAmounts(@NonNull final Loan loan, @NonNull final LocalDate tillDate, final boolean periodic,
            final boolean isFinal, final boolean chargeOnDueDate) {
        final LoanProductRelatedDetail productDetail = loan.getLoanProductRelatedDetail();
        final MonetaryCurrency currency = productDetail.getCurrency();
        final LoanScheduleGenerator scheduleGenerator = loanScheduleFactory.create(productDetail.getLoanScheduleType(),
                productDetail.getInterestMethod());
        final int firstInstallmentNumber = fetchFirstNormalInstallmentNumber(loan.getRepaymentScheduleInstallments());
        final LocalDate interestCalculationTillDate = loan.isProgressiveSchedule()
                && loan.getLoanProductRelatedDetail().isInterestRecognitionOnDisbursementDate() ? tillDate.plusDays(1L) : tillDate;
        final List<LoanRepaymentScheduleInstallment> installments = isFinal ? loan.getRepaymentScheduleInstallments()
                : getInstallmentsToAccrue(loan, interestCalculationTillDate, periodic, chargeOnDueDate);
        final AccrualPeriodsData accrualPeriods = AccrualPeriodsData.create(installments, firstInstallmentNumber, currency);
        for (LoanRepaymentScheduleInstallment installment : installments) {
            addInterestAccrual(loan, interestCalculationTillDate, scheduleGenerator, installment, accrualPeriods);
            addChargeAccrual(loan, tillDate, chargeOnDueDate, installment, accrualPeriods);
        }
        return accrualPeriods;
    }

    @NonNull
    private List<LoanRepaymentScheduleInstallment> getInstallmentsToAccrue(@NonNull final Loan loan, @NonNull final LocalDate tillDate,
            final boolean periodic, final boolean chargeOnDueDate) {
        final LocalDate organisationStartDate = this.configurationDomainService.retrieveOrganisationStartDate();
        final int firstInstallmentNumber = fetchFirstNormalInstallmentNumber(loan.getRepaymentScheduleInstallments());
        return loan.getRepaymentScheduleInstallments(i -> !i.isDownPayment()
                && (!chargeOnDueDate || (periodic ? !isBeforePeriod(tillDate, i, i.getInstallmentNumber().equals(firstInstallmentNumber))
                        : isFullPeriod(tillDate, i)))
                && !isAfterPeriod(organisationStartDate, i));
    }

    private void addInterestAccrual(@NonNull final Loan loan, @NonNull final LocalDate tillDate,
            final LoanScheduleGenerator scheduleGenerator, @NonNull final LoanRepaymentScheduleInstallment installment,
            @NonNull final AccrualPeriodsData accrualPeriods) {
        if (installment.isAdditional() || installment.isReAged()) {
            return;
        }
        final AccrualPeriodData period = accrualPeriods.getPeriodByInstallmentNumber(installment.getInstallmentNumber());
        final MonetaryCurrency currency = accrualPeriods.getCurrency();
        Money interest = null;
        final boolean isPastPeriod = isAfterPeriod(tillDate, installment);
        final boolean isInPeriod = isInPeriod(tillDate, installment, false);
        if (isPastPeriod || loan.isClosed() || loanBalanceService.isOverPaid(loan)) {
            interest = installment.getInterestCharged(currency).minus(installment.getCreditedInterest());
        } else {
            if (isInPeriod) { // first period first day is not accrued
                interest = scheduleGenerator.getPeriodInterestTillDate(installment, tillDate);
            }
        }
        period.setInterestAmount(interest);
        Money accruable = null;
        Money transactionWaived = null;
        if (!MathUtil.isEmpty(interest)) {
            transactionWaived = MathUtil.toMoney(calcInterestTransactionWaivedAmount(installment, tillDate), currency);
            Money unrecognizedWaived = MathUtil.toMoney(calcInterestUnrecognizedWaivedAmount(installment, accrualPeriods, tillDate),
                    currency);
            // unrecognized maximum is the waived portion which is not covered by waiver transactions
            unrecognizedWaived = MathUtil.min(unrecognizedWaived,
                    MathUtil.minusToZero(installment.getInterestWaived(currency), transactionWaived), false);
            period.setUnrecognizedWaive(unrecognizedWaived);
            final Money waived = isPastPeriod ? installment.getInterestWaived(currency)
                    : MathUtil.plus(transactionWaived, unrecognizedWaived);
            accruable = MathUtil.minusToZero(period.getInterestAmount(), waived);
        }
        period.setInterestAccruable(accruable);
        final Money transactionAccrued = MathUtil.toMoney(calcInterestAccruedAmount(installment, accrualPeriods, tillDate), currency);
        period.setTransactionAccrued(transactionAccrued);
        final Money accrued = MathUtil.minusToZero(transactionAccrued, transactionWaived);
        period.setInterestAccrued(accrued);
    }

    @NonNull
    private BigDecimal calcInterestTransactionWaivedAmount(@NonNull LoanRepaymentScheduleInstallment installment,
            @NonNull LocalDate tillDate) {
        // Queried, not read from installment.getLoanTransactionToRepaymentScheduleMappings(): loading that collection
        // here leaves it holding rows a later replay in the same unit of work deletes when it replaces a transaction
        // (foreclosure accrues, then replays), and the next save of the loan fails on them.
        if (installment.getId() == null) {
            // not saved yet (the truncated installment of a foreclosure): no transaction is mapped to it
            return BigDecimal.ZERO;
        }
        return MathUtil.nullToZero(loanTransactionRepository.findInterestWaivedAmountByInstallmentAndDate(installment, tillDate));
    }

    @NonNull
    private BigDecimal calcInterestUnrecognizedWaivedAmount(@NonNull LoanRepaymentScheduleInstallment installment,
            @NonNull AccrualPeriodsData accrualPeriods, @NonNull LocalDate tillDate) {
        // unrecognized amount of the transaction is not mapped to installments
        LocalDate dueDate = installment.getDueDate();
        LocalDate toDate = DateUtils.isBefore(dueDate, tillDate) ? dueDate : tillDate;
        Loan loan = installment.getLoan();
        BigDecimal totalUnrecognized = loanTransactionRepository.findTotalUnrecognizedIncomeFromInterestWaiverByLoanAndDate(loan, toDate);
        // total unrecognized amount from previous periods
        BigDecimal prevUnrecognized = accrualPeriods.getPeriods().stream()
                .filter(p -> p.getInstallmentNumber() < installment.getInstallmentNumber())
                .map(p -> MathUtil.toBigDecimal(p.getUnrecognizedWaive())).reduce(BigDecimal.ZERO, MathUtil::add);
        // unrecognized amount left for this period (and maybe more)
        return MathUtil.min(installment.getInterestWaived(), MathUtil.subtractToZero(totalUnrecognized, prevUnrecognized), false);
    }

    @NonNull
    private BigDecimal calcInterestAccruedAmount(@NonNull LoanRepaymentScheduleInstallment installment,
            @NonNull AccrualPeriodsData accrualPeriods, @NonNull LocalDate tillDate) {
        Loan loan = installment.getLoan();
        BigDecimal accruedFromTransactions;
        if (isProgressiveAccrual(loan)) {
            BigDecimal totalAccrued = loanTransactionRepository.findTotalInterestAccruedAmount(loan);
            BigDecimal prevAccrued = accrualPeriods.getPeriods().stream()
                    .filter(p -> p.getInstallmentNumber() < installment.getInstallmentNumber())
                    .map(p -> MathUtil.toBigDecimal(p.getTransactionAccrued())).reduce(BigDecimal.ZERO, MathUtil::add);
            accruedFromTransactions = MathUtil.subtractToZero(totalAccrued, prevAccrued);
            // if this is the current-last period, all the remaining accrued amount is added
            accruedFromTransactions = isInPeriod(tillDate, installment, false) ? accruedFromTransactions
                    : MathUtil.min(installment.getInterestAccrued(), accruedFromTransactions, false);
        } else {
            accruedFromTransactions = isFullPeriod(tillDate, installment) ? installment.getInterestAccrued()
                    : loanTransactionRepository.findAccrualInterestInPeriod(loan, installment.getFromDate(), installment.getDueDate());
        }

        return accruedFromTransactions;
    }

    private void addChargeAccrual(@NonNull final Loan loan, @NonNull final LocalDate tillDate, final boolean chargeOnDueDate,
            @NonNull final LoanRepaymentScheduleInstallment installment, @NonNull final AccrualPeriodsData accrualPeriods) {
        final AccrualPeriodData period = accrualPeriods.getPeriodByInstallmentNumber(installment.getInstallmentNumber());
        final LocalDate dueDate = installment.getDueDate();
        final Collection<LoanCharge> loanCharges = loan
                .getLoanCharges(lc -> !lc.isDueAtDisbursement() && (lc.isInstalmentFee() ? !DateUtils.isBefore(tillDate, dueDate)
                        : isChargeDue(lc, tillDate, chargeOnDueDate, installment, period.isFirstPeriod())));
        for (LoanCharge loanCharge : loanCharges) {
            if (loanCharge.isActive()) {
                addChargeAccrual(loanCharge, tillDate, chargeOnDueDate, installment, accrualPeriods);
            }
        }
    }

    private void addChargeAccrual(@NonNull final LoanCharge loanCharge, @NonNull final LocalDate tillDate, final boolean chargeOnDueDate,
            @NonNull final LoanRepaymentScheduleInstallment installment, @NonNull final AccrualPeriodsData accrualPeriods) {
        final MonetaryCurrency currency = accrualPeriods.getCurrency();
        final Integer firstInstallmentNumber = accrualPeriods.getFirstInstallmentNumber();
        final boolean installmentFee = loanCharge.isInstalmentFee();
        final LocalDate chargeDate = loanCharge.getDueDate() != null ? loanCharge.getDueDate()
                : loanCharge.isDueAtForeclosure() ? tillDate : loanCharge.getSubmittedOnDate();
        final LoanRepaymentScheduleInstallment dueInstallment = (installmentFee || chargeOnDueDate) ? installment
                : loanCharge.getLoan().getRepaymentScheduleInstallment(
                        i -> isInPeriod(chargeDate, i, i.getInstallmentNumber().equals(firstInstallmentNumber)));
        final AccrualPeriodData duePeriod = accrualPeriods.getPeriodByInstallmentNumber(dueInstallment.getInstallmentNumber());
        final boolean isFullPeriod = isFullPeriod(tillDate, dueInstallment);

        Money chargeAmount;
        Money waived;
        Collection<LoanChargePaidBy> paidBys;
        Long installmentChargeId = null;
        if (installmentFee) {
            final LoanInstallmentCharge installmentCharge = loanCharge.getInstallmentLoanCharge(dueInstallment.getInstallmentNumber());
            if (installmentCharge == null) {
                return;
            }
            chargeAmount = installmentCharge.getAmount(currency);
            paidBys = loanCharge.getLoanChargePaidBy(pb -> dueInstallment.getInstallmentNumber().equals(pb.getInstallmentNumber()));
            waived = isFullPeriod ? installmentCharge.getAmountWaived(currency)
                    : MathUtil.toMoney(calcChargeWaivedAmount(paidBys, tillDate), currency);
            installmentChargeId = installmentCharge.getId();
        } else {
            chargeAmount = loanCharge.getAmount(currency);
            paidBys = loanCharge.getLoanChargePaidBySet();
            waived = isFullPeriod ? loanCharge.getAmountWaived(currency)
                    : MathUtil.toMoney(calcChargeWaivedAmount(paidBys, tillDate), currency);
        }
        final AccrualChargeData chargeData = new AccrualChargeData(loanCharge.getId(), installmentChargeId, loanCharge.isPenaltyCharge())
                .setChargeAmount(chargeAmount);

        final Money unrecognizedWaived = MathUtil
                .toMoney(loanTransactionRepository.findChargeUnrecognizedWaivedAmount(loanCharge, tillDate), currency);
        final Money transactionWaived = MathUtil.minusToZero(waived, unrecognizedWaived);
        // For installment fees, use installment-specific accrual amount
        Money transactionAccrued;
        if (installmentFee && installmentChargeId != null) {
            transactionAccrued = MathUtil.toMoney(
                    loanTransactionRepository.findChargeAccrualAmountByInstallment(loanCharge, dueInstallment.getInstallmentNumber()),
                    currency);
        } else {
            transactionAccrued = MathUtil.toMoney(loanTransactionRepository.findChargeAccrualAmount(loanCharge), currency);
        }

        // When charge was accrued and then waived, do not subtract waived from accruable
        final boolean accruedThenWaived = MathUtil.isGreaterThanZero(transactionAccrued) && MathUtil.isGreaterThanZero(waived);
        chargeData.setChargeAccruable(accruedThenWaived ? chargeAmount : MathUtil.minusToZero(chargeAmount, waived));

        chargeData.setTransactionAccrued(transactionAccrued);
        chargeData.setChargeAccrued(MathUtil.minusToZero(transactionAccrued, transactionWaived));

        duePeriod.addCharge(chargeData);
    }

    @NonNull
    private BigDecimal calcChargeWaivedAmount(@NonNull final Collection<LoanChargePaidBy> loanChargePaidBy,
            @NonNull final LocalDate tillDate) {
        return loanChargePaidBy.stream().filter(pb -> {
            final LoanTransaction t = pb.getLoanTransaction();
            return !t.isReversed() && t.isWaiveCharge() && !DateUtils.isAfter(t.getTransactionDate(), tillDate);
        }).map(LoanChargePaidBy::getAmount).reduce(BigDecimal.ZERO, MathUtil::add);
    }

    private boolean isChargeDue(@NonNull final LoanCharge loanCharge, @NonNull final LocalDate tillDate, boolean chargeOnDueDate,
            final LoanRepaymentScheduleInstallment installment, final boolean isFirstPeriod) {
        final LocalDate fromDate = installment.getFromDate();
        final LocalDate dueDate = installment.getDueDate();
        final LocalDate toDate = DateUtils.isBefore(dueDate, tillDate) ? dueDate : tillDate;
        final LocalDate chargeDueDate = loanCharge.getDueLocalDate();
        if (chargeDueDate == null) {
            if (loanCharge.isDueAtForeclosure()) {
                // a foreclosure charge has no due date and is submitted on the business date, which is after the
                // foreclosure date when the foreclosure is backdated: it falls due in the period that ends on tillDate
                return isInPeriod(tillDate, fromDate, toDate, isFirstPeriod);
            }
            log.debug("Loan charge {} has no due date, accruing it by its submitted date", loanCharge.getId());
            return isInPeriod(loanCharge.getSubmittedOnDate(), fromDate, toDate, isFirstPeriod);
        }
        chargeOnDueDate = chargeOnDueDate || chargeDueDate.isBefore(loanCharge.getSubmittedOnDate());
        return chargeOnDueDate ? loanCharge.isDueInPeriod(fromDate, toDate, isFirstPeriod)
                : isInPeriod(loanCharge.getSubmittedOnDate(), fromDate, toDate, isFirstPeriod);
    }

    private LoanTransaction createOrMergeAccrualTransaction(@NonNull final Loan loan, LoanTransaction transaction,
            final LocalDate transactionDate, final AccrualPeriodData accrualPeriod, final List<LoanTransaction> accrualTransactions,
            final Money interest, final Money fee, final Money penalty, final boolean adjustment) {
        if (transaction == null) {
            transaction = addAccrualTransaction(loan, transactionDate, accrualPeriod, interest, fee, penalty, adjustment);
            if (transaction != null) {
                accrualTransactions.add(transaction);
            }
        } else {
            mergeAccrualTransaction(transaction, accrualPeriod, interest, fee, penalty, adjustment);
        }
        return transaction;
    }

    private LoanTransaction addAccrualTransaction(@NonNull Loan loan, @NonNull LocalDate transactionDate, AccrualPeriodData accrualPeriod,
            Money interestPortion, Money feePortion, Money penaltyPortion, boolean adjustment) {
        interestPortion = MathUtil.negativeToZero(interestPortion);
        BigDecimal interest = MathUtil.toBigDecimal(interestPortion);
        feePortion = MathUtil.negativeToZero(feePortion);
        BigDecimal fee = MathUtil.toBigDecimal(feePortion);
        penaltyPortion = MathUtil.negativeToZero(penaltyPortion);
        BigDecimal penalty = MathUtil.toBigDecimal(penaltyPortion);
        BigDecimal amount = MathUtil.add(interest, fee, penalty);
        if (!MathUtil.isGreaterThanZero(amount)) {
            return null;
        }
        // For NPA loans, create both ACCRUAL_SUSPENSE and ACCRUAL transactions
        final boolean isNpa = loan.isNpa();
        LoanTransaction transaction = adjustment
                ? accrualAdjustment(loan, loan.getOffice(), transactionDate, amount, interest, fee, penalty, externalIdFactory.create())
                : accrueTransaction(loan, loan.getOffice(), transactionDate, amount, interest, fee, penalty, externalIdFactory.create());
        final RoundingMode taxRoundingMode = configurationDomainService.getTaxRoundingMode();

        // update repayment schedule portions
        addTransactionMappings(transaction, accrualPeriod, adjustment, taxRoundingMode);
        LoanTransaction savedTransaction = loanTransactionRepository.save(transaction);
        loan.addLoanTransaction(savedTransaction);

        // For NPA loans with periodic accrual accounting, also create ACCRUAL_SUSPENSE transaction with the same
        // amounts
        if (isNpa && !adjustment && loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            addAccrualSuspenseTransaction(loan, savedTransaction, accrualPeriod, true, taxRoundingMode);
        }

        return savedTransaction;
    }

    private LoanTransaction addAccrualSuspenseTransaction(@NonNull Loan loan, @NonNull LoanTransaction sourceTransaction,
            boolean postJournalEntries) {
        return addAccrualSuspenseTransaction(loan, sourceTransaction, null, postJournalEntries,
                configurationDomainService.getTaxRoundingMode());
    }

    private LoanTransaction addAccrualSuspenseTransaction(@NonNull Loan loan, @NonNull LoanTransaction sourceTransaction,
            AccrualPeriodData accrualPeriod, boolean postJournalEntries, RoundingMode taxRoundingMode) {
        // Create ACCRUAL_SUSPENSE transaction with same amounts as source
        LoanTransaction suspenseTransaction = LoanTransaction.accrueSuspenseTransaction(loan, loan.getOffice(),
                sourceTransaction.getTransactionDate(), sourceTransaction.getAmount(), sourceTransaction.getInterestPortion(),
                sourceTransaction.getFeeChargesPortion(), sourceTransaction.getPenaltyChargesPortion(), externalIdFactory.create());

        // Copy repayment schedule mappings from the source ACCRUAL transaction
        if (sourceTransaction.getLoanTransactionToRepaymentScheduleMappings() != null
                && !sourceTransaction.getLoanTransactionToRepaymentScheduleMappings().isEmpty()) {
            List<LoanTransactionToRepaymentScheduleMapping> newMappings = new ArrayList<>();
            MonetaryCurrency currency = loan.getCurrency();
            for (LoanTransactionToRepaymentScheduleMapping originalMapping : sourceTransaction
                    .getLoanTransactionToRepaymentScheduleMappings()) {
                LoanRepaymentScheduleInstallment installment = originalMapping.getLoanRepaymentScheduleInstallment();
                Money principalPortion = originalMapping.getPrincipalPortion() != null
                        ? Money.of(currency, originalMapping.getPrincipalPortion())
                        : Money.zero(currency);
                Money interestPortion = originalMapping.getInterestPortion() != null
                        ? Money.of(currency, originalMapping.getInterestPortion())
                        : Money.zero(currency);
                Money feeChargesPortion = originalMapping.getFeeChargesPortion() != null
                        ? Money.of(currency, originalMapping.getFeeChargesPortion())
                        : Money.zero(currency);
                Money penaltyChargesPortion = originalMapping.getPenaltyChargesPortion() != null
                        ? Money.of(currency, originalMapping.getPenaltyChargesPortion())
                        : Money.zero(currency);
                newMappings.add(LoanTransactionToRepaymentScheduleMapping.createFrom(suspenseTransaction, installment, principalPortion,
                        interestPortion, feeChargesPortion, penaltyChargesPortion));
            }
            suspenseTransaction.addLoanTransactionToRepaymentScheduleMappings(newMappings);
        }

        // Use addTransactionMappings if AccrualPeriodData is available, otherwise copy charges manually
        if (accrualPeriod != null) {
            addTransactionMappings(suspenseTransaction, accrualPeriod, false, taxRoundingMode);
        } else if (sourceTransaction.getLoanChargesPaid() != null && !sourceTransaction.getLoanChargesPaid().isEmpty()) {
            // Fallback: manually copy charge mappings when AccrualPeriodData is not available
            List<LoanChargePaidBy> newChargePaidByList = new ArrayList<>();
            for (LoanChargePaidBy originalChargePaidBy : sourceTransaction.getLoanChargesPaid()) {
                LoanChargePaidBy newChargePaidBy = new LoanChargePaidBy(suspenseTransaction, originalChargePaidBy.getLoanCharge(),
                        originalChargePaidBy.getAmount(), originalChargePaidBy.getInstallmentNumber(), taxRoundingMode);
                newChargePaidByList.add(newChargePaidBy);
            }
            suspenseTransaction.updateLoanChargePaidMappings(newChargePaidByList, taxRoundingMode);
        }

        LoanTransaction savedSuspenseTransaction = loanTransactionRepository.save(suspenseTransaction);
        loanTransactionRepository.flush(); // Flush to ensure ID is available for journal entry posting
        loan.addLoanTransaction(savedSuspenseTransaction);

        if (postJournalEntries) {
            journalEntryPoster.postJournalEntriesForLoanTransaction(savedSuspenseTransaction, false, false);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanAccrualTransactionCreatedBusinessEvent(savedSuspenseTransaction));
        }

        return savedSuspenseTransaction;
    }

    private void mergeAccrualTransaction(@NonNull final LoanTransaction transaction, final AccrualPeriodData accrualPeriod,
            Money interestPortion, Money feePortion, Money penaltyPortion, final boolean adjustment) {
        interestPortion = MathUtil.negativeToZero(interestPortion);
        feePortion = MathUtil.negativeToZero(feePortion);
        penaltyPortion = MathUtil.negativeToZero(penaltyPortion);
        if (MathUtil.isEmpty(interestPortion) && MathUtil.isEmpty(feePortion) && MathUtil.isEmpty(penaltyPortion)) {
            return;
        }

        transaction.updateComponentsAndTotal(null, interestPortion, feePortion, penaltyPortion);
        // update repayment schedule portions
        addTransactionMappings(transaction, accrualPeriod, adjustment, configurationDomainService.getTaxRoundingMode());
    }

    private void addTransactionMappings(@NonNull final LoanTransaction transaction, final AccrualPeriodData accrualPeriod,
            final boolean adjustment, final RoundingMode taxRoundingMode) {
        if (accrualPeriod == null) {
            return;
        }
        final Loan loan = transaction.getLoan();
        final Integer installmentNumber = accrualPeriod.getInstallmentNumber();
        final LoanRepaymentScheduleInstallment installment = loan.fetchRepaymentScheduleInstallment(installmentNumber);

        // add charges paid by mappings
        addPaidByMappings(transaction, installment, accrualPeriod, adjustment, taxRoundingMode);
    }

    private void addPaidByMappings(@NonNull final LoanTransaction transaction, final LoanRepaymentScheduleInstallment installment,
            final AccrualPeriodData accrualPeriod, final boolean adjustment, final RoundingMode taxRoundingMode) {
        final Loan loan = installment.getLoan();
        final MonetaryCurrency currency = loan.getCurrency();
        for (AccrualChargeData accrualCharge : accrualPeriod.getCharges()) {
            final Money chargeAccruable = MathUtil.nullToZero(accrualCharge.getChargeAccruable(), currency);
            Money chargePortion = MathUtil.minus(chargeAccruable, accrualCharge.getChargeAccrued());
            chargePortion = MathUtil.negativeToZero(adjustment ? MathUtil.negate(chargePortion) : chargePortion);
            if (MathUtil.isEmpty(chargePortion)) {
                continue;
            }
            final BigDecimal chargeAmount = MathUtil.toBigDecimal(chargePortion);
            final LoanCharge loanCharge = loanChargeService.fetchLoanChargesById(loan, accrualCharge.getLoanChargeId());
            final LoanChargePaidBy paidBy = new LoanChargePaidBy(transaction, loanCharge, chargeAmount, installment.getInstallmentNumber(),
                    taxRoundingMode);
            transaction.getLoanChargesPaid().add(paidBy);
            final Long installmentChargeId = accrualCharge.getLoanInstallmentChargeId();
            if (installmentChargeId != null) {
                final LoanInstallmentCharge installmentCharge = new LoanInstallmentCharge(chargeAmount, loanCharge, installment);
                loanCharge.getLoanInstallmentCharge().add(installmentCharge);
                installment.getInstallmentCharges().add(installmentCharge);
            }
        }
    }

    private boolean isFullPeriod(@NonNull final LocalDate tillDate, @NonNull final LoanRepaymentScheduleInstallment installment) {
        return isAfterPeriod(tillDate, installment) || DateUtils.isEqual(tillDate, installment.getDueDate());
    }

    // ReprocessAccruals

    private void reprocessPeriodicAccruals(Loan loan, final List<LoanTransaction> accrualTransactions, final boolean addEvent) {
        if (loan.isChargedOff()) {
            return;
        }
        final boolean isChargeOnDueDate = isChargeOnDueDate();
        ensureAccrualTransactionMappings(loan, isChargeOnDueDate);
        LoanRepaymentScheduleInstallment lastInstallment = loan.getLastLoanRepaymentScheduleInstallment();
        LocalDate lastDueDate = lastInstallment.getDueDate();
        if (isProgressiveAccrual(loan)) {
            AccrualBalances accrualBalances = new AccrualBalances();
            accrualTransactions.forEach(lt -> {
                switch (lt.getTypeOf()) {
                    case ACCRUAL -> {
                        accrualBalances.setFeePortion(MathUtil.add(accrualBalances.getFeePortion(), lt.getFeeChargesPortion()));
                        accrualBalances.setPenaltyPortion(MathUtil.add(accrualBalances.getPenaltyPortion(), lt.getPenaltyChargesPortion()));
                        accrualBalances.setInterestPortion(MathUtil.add(accrualBalances.getInterestPortion(), lt.getInterestPortion()));
                    }
                    case ACCRUAL_ADJUSTMENT, ACCRUAL_WRITEOFF -> {
                        accrualBalances.setFeePortion(MathUtil.subtract(accrualBalances.getFeePortion(), lt.getFeeChargesPortion()));
                        accrualBalances
                                .setPenaltyPortion(MathUtil.subtract(accrualBalances.getPenaltyPortion(), lt.getPenaltyChargesPortion()));
                        accrualBalances
                                .setInterestPortion(MathUtil.subtract(accrualBalances.getInterestPortion(), lt.getInterestPortion()));
                    }
                    case ACCRUAL_SUSPENSE, ACCRUAL_SUSPENSE_REVERSE -> {
                        // income <-> NPA suspense reclassification: no effect on the accrued receivable
                    }
                    default -> throw new IllegalStateException("Unexpected value: " + lt.getTypeOf());
                }
            });
            for (LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
                BigDecimal maximumAccruableInterest = MathUtil.nullToZero(installment.getInterestCharged());
                BigDecimal maximumAccruableFee = MathUtil.nullToZero(installment.getFeeChargesCharged());
                BigDecimal maximumAccruablePenalty = MathUtil.nullToZero(installment.getPenaltyCharges());

                if (MathUtil.isLessThanOrEqualTo(maximumAccruableInterest, accrualBalances.getInterestPortion())) {
                    installment.setInterestAccrued(maximumAccruableInterest);
                    accrualBalances.setInterestPortion(accrualBalances.getInterestPortion().subtract(maximumAccruableInterest));
                } else {
                    installment.setInterestAccrued(accrualBalances.getInterestPortion());
                    accrualBalances.setInterestPortion(BigDecimal.ZERO);
                }

                if (MathUtil.isLessThanOrEqualTo(maximumAccruableFee, accrualBalances.getFeePortion())) {
                    installment.setFeeAccrued(maximumAccruableFee);
                    accrualBalances.setFeePortion(accrualBalances.getFeePortion().subtract(maximumAccruableFee));
                } else {
                    installment.setFeeAccrued(accrualBalances.getFeePortion());
                    accrualBalances.setFeePortion(BigDecimal.ZERO);
                }

                if (MathUtil.isLessThanOrEqualTo(maximumAccruablePenalty, accrualBalances.getPenaltyPortion())) {
                    installment.setPenaltyAccrued(maximumAccruablePenalty);
                    accrualBalances.setPenaltyPortion(accrualBalances.getPenaltyPortion().subtract(maximumAccruablePenalty));
                } else {
                    installment.setPenaltyAccrued(accrualBalances.getPenaltyPortion());
                    accrualBalances.setPenaltyPortion(BigDecimal.ZERO);
                }
            }
        } else {
            List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
            boolean isBasedOnSubmittedOnDate = !isChargeOnDueDate;
            for (LoanRepaymentScheduleInstallment installment : installments) {
                checkAndUpdateAccrualsForInstallment(loan, accrualTransactions, installments, isBasedOnSubmittedOnDate, installment,
                        addEvent);
            }
        }
        // reverse accruals after last installment
        reverseTransactionsAfter(loan, RECEIVABLE_ACCRUAL_TYPES, lastDueDate, addEvent);
    }

    private void reprocessNonPeriodicAccruals(Loan loan, final List<LoanTransaction> accrualTransactions, final boolean addEvent) {
        if (isProgressiveAccrual(loan)) {
            return;
        }
        final Money interestApplied = Money.of(loan.getCurrency(), loan.getSummary().getTotalInterestCharged());
        ExternalId externalId = ExternalId.empty();
        boolean isExternalIdAutoGenerationEnabled = configurationDomainService.isExternalIdAutoGenerationEnabled();

        for (LoanTransaction accrualTransaction : accrualTransactions) {
            if (accrualTransaction.getInterestPortion(loan.getCurrency()).isGreaterThanZero()) {
                if (accrualTransaction.getInterestPortion(loan.getCurrency()).isNotEqualTo(interestApplied)) {
                    accrualTransaction.reverse();
                    if (addEvent) {
                        journalEntryPoster.postJournalEntriesForLoanTransaction(accrualTransaction, false, false);
                        final LoanTransactionBusinessEvent businessEvent = new LoanAccrualAdjustmentTransactionBusinessEvent(
                                accrualTransaction);
                        businessEventNotifierService.notifyPostBusinessEvent(businessEvent);
                    }
                    if (isExternalIdAutoGenerationEnabled) {
                        externalId = ExternalId.generate();
                    }
                    final LoanTransaction interestAccrualTransaction = LoanTransaction.accrueInterest(loan.getOffice(), loan,
                            interestApplied, loan.getDisbursementDate(), externalId);
                    LoanTransaction savedInterestAccrualTransaction = loanTransactionRepository.save(interestAccrualTransaction);
                    loan.addLoanTransaction(savedInterestAccrualTransaction);
                    if (addEvent) {
                        journalEntryPoster.postJournalEntriesForLoanTransaction(savedInterestAccrualTransaction, false, false);
                        final LoanTransactionBusinessEvent businessEvent = new LoanAccrualTransactionCreatedBusinessEvent(
                                savedInterestAccrualTransaction);
                        businessEventNotifierService.notifyPostBusinessEvent(businessEvent);
                    }
                }
            } else {
                Set<LoanChargePaidBy> chargePaidBies = accrualTransaction.getLoanChargesPaid();
                for (final LoanChargePaidBy chargePaidBy : chargePaidBies) {
                    LoanCharge loanCharge = chargePaidBy.getLoanCharge();
                    Money chargeAmount = loanCharge.getAmount(loan.getCurrency());
                    if (chargeAmount.isNotEqualTo(accrualTransaction.getAmount(loan.getCurrency()))) {
                        accrualTransaction.reverse();
                        if (addEvent) {
                            journalEntryPoster.postJournalEntriesForLoanTransaction(accrualTransaction, false, false);
                            final LoanTransactionBusinessEvent businessEvent = new LoanAccrualAdjustmentTransactionBusinessEvent(
                                    accrualTransaction);
                            businessEventNotifierService.notifyPostBusinessEvent(businessEvent);
                        }
                        final LoanTransaction applyLoanChargeTransaction = loanChargeService.handleChargeAppliedTransaction(loan,
                                loanCharge, accrualTransaction.getTransactionDate());
                        if (applyLoanChargeTransaction != null) {
                            LoanTransaction savedApplyLoanChargeTransaction = loanTransactionRepository.save(applyLoanChargeTransaction);
                            if (addEvent) {
                                journalEntryPoster.postJournalEntriesForLoanTransaction(savedApplyLoanChargeTransaction, false, false);
                                final LoanTransactionBusinessEvent businessEvent = new LoanAccrualTransactionCreatedBusinessEvent(
                                        savedApplyLoanChargeTransaction);
                                businessEventNotifierService.notifyPostBusinessEvent(businessEvent);
                            }
                        }
                    }
                }
            }
        }
    }

    private void checkAndUpdateAccrualsForInstallment(Loan loan, List<LoanTransaction> accrualTransactions,
            List<LoanRepaymentScheduleInstallment> installments, boolean isBasedOnSubmittedOnDate,
            LoanRepaymentScheduleInstallment installment, final boolean addEvent) {
        MonetaryCurrency currency = loan.getCurrency();
        Money zero = Money.zero(currency);
        Money interest = zero;
        Money fee = zero;
        Money penalty = zero;
        for (LoanTransaction accrualTransaction : accrualTransactions) {
            // suspense reclassifications and waiver write-offs do not change the accrued amount; adjustments reduce it
            final int sign = accrualSign(accrualTransaction.getTypeOf());
            if (sign == 0) {
                continue;
            }
            LocalDate transactionDateForRange = getDateForRangeCalculation(accrualTransaction, isBasedOnSubmittedOnDate);
            boolean isInPeriod = isInPeriod(transactionDateForRange, installment, installments);
            if (isInPeriod) {
                if (sign < 0) {
                    interest = interest.minus(accrualTransaction.getInterestPortion(currency));
                    fee = fee.minus(accrualTransaction.getFeeChargesPortion(currency));
                    penalty = penalty.minus(accrualTransaction.getPenaltyChargesPortion(currency));
                    continue;
                }
                interest = MathUtil.plus(interest, accrualTransaction.getInterestPortion(currency));
                fee = MathUtil.plus(fee, accrualTransaction.getFeeChargesPortion(currency));
                penalty = MathUtil.plus(penalty, accrualTransaction.getPenaltyChargesPortion(currency));
                if (hasIncomeAmountChangedForInstallment(loan, installment, interest, fee, penalty, accrualTransaction)) {
                    interest = interest.minus(accrualTransaction.getInterestPortion(currency));
                    fee = fee.minus(accrualTransaction.getFeeChargesPortion(currency));
                    penalty = penalty.minus(accrualTransaction.getPenaltyChargesPortion(currency));
                    accrualTransaction.reverse();
                    if (addEvent) {
                        journalEntryPoster.postJournalEntriesForLoanTransaction(accrualTransaction, false, false);
                        final LoanTransactionBusinessEvent businessEvent = new LoanAccrualAdjustmentTransactionBusinessEvent(
                                accrualTransaction);
                        businessEventNotifierService.notifyPostBusinessEvent(businessEvent);
                    }
                    reverseAccrualSuspenseOf(accrualTransaction, accrualTransactions, currency, addEvent);
                }
            }
        }
        installment.updateAccrualPortion(MathUtil.negativeToZero(interest), MathUtil.negativeToZero(fee), MathUtil.negativeToZero(penalty));
    }

    /**
     * The ACCRUAL of an NPA loan is mirrored by an ACCRUAL_SUSPENSE with the same date and portions, which is reversed
     * together with its accrual.
     */
    private void reverseAccrualSuspenseOf(final LoanTransaction accrual, final List<LoanTransaction> accrualTransactions,
            final MonetaryCurrency currency, final boolean addEvent) {
        if (accrual.getTypeOf() != ACCRUAL) {
            return;
        }
        accrualTransactions.stream()
                .filter(transaction -> transaction.getTypeOf() == ACCRUAL_SUSPENSE && !transaction.isReversed()
                        && DateUtils.isEqual(transaction.getTransactionDate(), accrual.getTransactionDate())
                        && transaction.getInterestPortion(currency).isEqualTo(accrual.getInterestPortion(currency))
                        && transaction.getFeeChargesPortion(currency).isEqualTo(accrual.getFeeChargesPortion(currency))
                        && transaction.getPenaltyChargesPortion(currency).isEqualTo(accrual.getPenaltyChargesPortion(currency)))
                .findFirst().ifPresent(suspense -> reverseAccrual(suspense, addEvent));
    }

    private boolean hasIncomeAmountChangedForInstallment(Loan loan, LoanRepaymentScheduleInstallment installment, Money interest, Money fee,
            Money penalty, LoanTransaction loanTransaction) {
        // if installment income amount is changed or if loan is interest bearing and interest income not accrued
        return installment.getFeeChargesCharged(loan.getCurrency()).isLessThan(fee)
                || installment.getInterestCharged(loan.getCurrency()).isLessThan(interest)
                || installment.getPenaltyChargesCharged(loan.getCurrency()).isLessThan(penalty)
                || (loan.isInterestBearing() && DateUtils.isEqual(loan.getAccruedTill(), loanTransaction.getTransactionDate())
                        && !DateUtils.isEqual(loan.getAccruedTill(), installment.getDueDate()));
    }

    /**
     * Sign with which an accrual-family transaction contributes to an installment's accrued amount, as in
     * LoanTransactionRepository#findTotalInterestAccruedAmount: ACCRUAL adds, ACCRUAL_ADJUSTMENT reduces.
     * ACCRUAL_SUSPENSE and ACCRUAL_SUSPENSE_REVERSE are income / NPA-suspense reclassifications; ACCRUAL_WRITEOFF
     * follows a waiver, which the accrual calculation nets on its own, and is dated by the waiver rather than by the
     * installment it relates to.
     */
    private static int accrualSign(final LoanTransactionType type) {
        return switch (type) {
            case ACCRUAL -> 1;
            case ACCRUAL_ADJUSTMENT -> -1;
            default -> 0;
        };
    }

    private LocalDate getDateForRangeCalculation(LoanTransaction loanTransaction, boolean isChargeAccrualBasedOnSubmittedOnDate) {
        // check config for charge accrual date and return date
        return isChargeAccrualBasedOnSubmittedOnDate && !loanTransaction.getLoanChargesPaid().isEmpty()
                ? loanTransaction.getLoanChargesPaid().stream().findFirst().get().getLoanCharge().getEffectiveDueDate()
                : loanTransaction.getTransactionDate();
    }

    // IncomePosting

    private List<LoanInterestRecalcualtionAdditionalDetails> extractInterestRecalculationAdditionalDetails(Loan loan) {
        List<LoanInterestRecalcualtionAdditionalDetails> retDetails = new ArrayList<>();
        List<LoanRepaymentScheduleInstallment> repaymentSchedule = loan.getRepaymentScheduleInstallments();
        if (null != repaymentSchedule) {
            for (LoanRepaymentScheduleInstallment installment : repaymentSchedule) {
                if (null != installment.getLoanCompoundingDetails()) {
                    retDetails.addAll(installment.getLoanCompoundingDetails());
                }
            }
        }
        retDetails.sort(Comparator.comparing(LoanInterestRecalcualtionAdditionalDetails::getEffectiveDate));
        return retDetails;
    }

    private void addUpdateIncomeAndAccrualTransaction(Loan loan, LoanInterestRecalcualtionAdditionalDetails compoundingDetail,
            LocalDate lastCompoundingDate, boolean addEvent) {
        BigDecimal interest = BigDecimal.ZERO;
        BigDecimal fee = BigDecimal.ZERO;
        BigDecimal penalties = BigDecimal.ZERO;
        HashMap<String, Object> feeDetails = new HashMap<>();

        if (loan.getLoanInterestRecalculationDetails().getInterestRecalculationCompoundingMethod()
                .equals(InterestRecalculationCompoundingMethod.INTEREST)) {
            interest = compoundingDetail.getAmount();
        } else if (loan.getLoanInterestRecalculationDetails().getInterestRecalculationCompoundingMethod()
                .equals(InterestRecalculationCompoundingMethod.FEE)) {
            determineFeeDetails(loan, lastCompoundingDate, compoundingDetail.getEffectiveDate(), feeDetails);
            fee = (BigDecimal) feeDetails.get(Loan.FEE);
            penalties = (BigDecimal) feeDetails.get(Loan.PENALTIES);
        } else if (loan.getLoanInterestRecalculationDetails().getInterestRecalculationCompoundingMethod()
                .equals(InterestRecalculationCompoundingMethod.INTEREST_AND_FEE)) {
            determineFeeDetails(loan, lastCompoundingDate, compoundingDetail.getEffectiveDate(), feeDetails);
            fee = (BigDecimal) feeDetails.get(Loan.FEE);
            penalties = (BigDecimal) feeDetails.get(Loan.PENALTIES);
            interest = compoundingDetail.getAmount().subtract(fee).subtract(penalties);
        }

        ExternalId externalId = ExternalId.empty();
        if (configurationDomainService.isExternalIdAutoGenerationEnabled()) {
            externalId = ExternalId.generate();
        }

        createUpdateIncomePostingTransaction(loan, compoundingDetail, interest, fee, penalties, externalId);
        createUpdateAccrualTransaction(loan, compoundingDetail, interest, fee, penalties, feeDetails, externalId, addEvent);
        loanBalanceService.updateLoanOutstandingBalances(loan);
    }

    private void createUpdateIncomePostingTransaction(Loan loan, LoanInterestRecalcualtionAdditionalDetails compoundingDetail,
            BigDecimal interest, BigDecimal fee, BigDecimal penalties, ExternalId externalId) {
        final Optional<LoanTransaction> incomeTransaction = loanTransactionRepository.findNonReversedByLoanAndTypesAndDate(loan,
                Set.of(INCOME_POSTING), compoundingDetail.getEffectiveDate());
        if (incomeTransaction.isEmpty()) {
            final LoanTransaction transaction = LoanTransaction.incomePosting(loan, loan.getOffice(), compoundingDetail.getEffectiveDate(),
                    compoundingDetail.getAmount(), interest, fee, penalties, externalId);
            final LoanTransaction savedTransaction = loanTransactionRepository.save(transaction);
            loan.addLoanTransaction(savedTransaction);
            journalEntryPoster.postJournalEntriesForLoanTransaction(savedTransaction, false, false);
        } else if (incomeTransaction.get().getAmount(loan.getCurrency()).getAmount().compareTo(compoundingDetail.getAmount()) != 0) {
            incomeTransaction.get().reverse();
            journalEntryPoster.postJournalEntriesForLoanTransaction(incomeTransaction.get(), false, false);
            final LoanTransaction transaction = LoanTransaction.incomePosting(loan, loan.getOffice(), compoundingDetail.getEffectiveDate(),
                    compoundingDetail.getAmount(), interest, fee, penalties, externalId);
            final LoanTransaction savedTransaction = loanTransactionRepository.save(transaction);
            loan.addLoanTransaction(savedTransaction);
            journalEntryPoster.postJournalEntriesForLoanTransaction(savedTransaction, false, false);
        }
    }

    private void createUpdateAccrualTransaction(Loan loan, LoanInterestRecalcualtionAdditionalDetails compoundingDetail,
            BigDecimal interest, BigDecimal fee, BigDecimal penalties, HashMap<String, Object> feeDetails, ExternalId externalId,
            boolean addEvent) {
        if (configurationDomainService.isExternalIdAutoGenerationEnabled()) {
            externalId = ExternalId.generate();
        }

        if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            final Optional<LoanTransaction> accrualTransaction = loanTransactionRepository.findNonReversedByLoanAndTypesAndDate(loan,
                    Set.of(LoanTransactionType.ACCRUAL, LoanTransactionType.ACCRUAL_ADJUSTMENT, LoanTransactionType.ACCRUAL_SUSPENSE),
                    compoundingDetail.getEffectiveDate());

            if (accrualTransaction.isEmpty() || !MathUtil.isEqualTo(accrualTransaction.get().getAmount(), compoundingDetail.getAmount())) {
                accrualTransaction.ifPresent(accrualTrans -> {
                    accrualTrans.reverse();
                    if (addEvent) {
                        journalEntryPoster.postJournalEntriesForLoanTransaction(accrualTrans, false, false);
                        final LoanTransactionBusinessEvent businessEvent = new LoanAccrualAdjustmentTransactionBusinessEvent(accrualTrans);
                        businessEventNotifierService.notifyPostBusinessEvent(businessEvent);
                    }
                });
                // Always create ACCRUAL transaction first
                LoanTransaction accrual = LoanTransaction.accrueTransaction(loan, loan.getOffice(), compoundingDetail.getEffectiveDate(),
                        compoundingDetail.getAmount(), interest, fee, penalties, externalId);
                updateLoanChargesPaidBy(loan, accrual, feeDetails, null);
                LoanTransaction savedAccrual = loanTransactionRepository.save(accrual);
                loan.addLoanTransaction(savedAccrual);
                if (addEvent) {
                    journalEntryPoster.postJournalEntriesForLoanTransaction(savedAccrual, false, false);
                    final LoanTransactionBusinessEvent businessEvent = new LoanAccrualTransactionCreatedBusinessEvent(savedAccrual);
                    businessEventNotifierService.notifyPostBusinessEvent(businessEvent);
                }

                // For NPA loans with periodic accrual accounting, also create ACCRUAL_SUSPENSE transaction with the
                // same amounts
                if (loan.isNpa() && loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
                    addAccrualSuspenseTransaction(loan, savedAccrual, addEvent);
                }
            }
        }
    }

    // LoanClosure

    private void processIncomeAndAccrualTransactionOnLoanClosure(Loan loan) {
        // TODO analyze progressive accrual case
        if (loan.getLoanInterestRecalculationDetails() != null
                && loan.getLoanInterestRecalculationDetails().isCompoundingToBePostedAsTransaction()
                && loan.getStatus().isClosedObligationsMet() && !loan.isNpa() && !loan.isChargedOff()) {

            LocalDate closedDate = loan.getClosedOnDate();
            reverseTransactionsOnOrAfter(loan, Set.of(INCOME_POSTING, ACCRUAL, ACCRUAL_ADJUSTMENT), closedDate);

            final Map<String, BigDecimal> cumulativeIncomeFromInstallments = new HashMap<>();
            determineCumulativeIncomeFromInstallments(loan, cumulativeIncomeFromInstallments);

            final CumulativeIncomeFromIncomePosting cumulativeIncomeFromIncomePosting = loanTransactionRepository
                    .findCumulativeIncomeByLoanAndType(loan);

            final BigDecimal interestToPost = cumulativeIncomeFromInstallments.get(Loan.INTEREST)
                    .subtract(cumulativeIncomeFromIncomePosting.interestAmount());
            final BigDecimal feeToPost = cumulativeIncomeFromInstallments.get(Loan.FEE)
                    .subtract(cumulativeIncomeFromIncomePosting.feeAmount());
            final BigDecimal penaltyToPost = cumulativeIncomeFromInstallments.get(Loan.PENALTY)
                    .subtract(cumulativeIncomeFromIncomePosting.penaltyAmount());
            final BigDecimal amountToPost = interestToPost.add(feeToPost).add(penaltyToPost);

            createIncomePostingAndAccrualTransactionOnLoanClosure(loan, closedDate, interestToPost, feeToPost, penaltyToPost, amountToPost);
        }
        loanBalanceService.updateLoanOutstandingBalances(loan);
    }

    private void determineCumulativeIncomeFromInstallments(final Loan loan,
            final Map<String, BigDecimal> cumulativeIncomeFromInstallments) {
        BigDecimal interest = BigDecimal.ZERO;
        BigDecimal fee = BigDecimal.ZERO;
        BigDecimal penalty = BigDecimal.ZERO;
        List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        for (LoanRepaymentScheduleInstallment installment : installments) {
            interest = interest.add(installment.getInterestCharged(loan.getCurrency()).getAmount());
            fee = fee.add(installment.getFeeChargesCharged(loan.getCurrency()).getAmount());
            penalty = penalty.add(installment.getPenaltyChargesCharged(loan.getCurrency()).getAmount());
        }
        cumulativeIncomeFromInstallments.put(Loan.INTEREST, interest);
        cumulativeIncomeFromInstallments.put(Loan.FEE, fee);
        cumulativeIncomeFromInstallments.put(Loan.PENALTY, penalty);
    }

    private void createIncomePostingAndAccrualTransactionOnLoanClosure(Loan loan, LocalDate closedDate, BigDecimal interestToPost,
            BigDecimal feeToPost, BigDecimal penaltyToPost, BigDecimal amountToPost) {
        ExternalId externalId = ExternalId.empty();
        boolean isExternalIdAutoGenerationEnabled = configurationDomainService.isExternalIdAutoGenerationEnabled();

        if (isExternalIdAutoGenerationEnabled) {
            externalId = ExternalId.generate();
        }
        LoanTransaction finalIncomeTransaction = LoanTransaction.incomePosting(loan, loan.getOffice(), closedDate, amountToPost,
                interestToPost, feeToPost, penaltyToPost, externalId);
        LoanTransaction savedFinalIncomeTransaction = loanTransactionRepository.save(finalIncomeTransaction);
        loan.addLoanTransaction(savedFinalIncomeTransaction);
        journalEntryPoster.postJournalEntriesForLoanTransaction(savedFinalIncomeTransaction, false, false);

        if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            final LocalDate lastAccruedDate = loanTransactionRepository
                    .findLastNonReversedTransactionDateByLoanAndTypes(loan, ACCRUAL_TYPES) //
                    .orElse(loan.getDisbursementDate());

            HashMap<String, Object> feeDetails = new HashMap<>();
            determineFeeDetails(loan, lastAccruedDate, closedDate, feeDetails);
            if (isExternalIdAutoGenerationEnabled) {
                externalId = ExternalId.generate();
            }
            LoanTransaction finalAccrual = LoanTransaction.accrueTransaction(loan, loan.getOffice(), closedDate, amountToPost,
                    interestToPost, feeToPost, penaltyToPost, externalId);
            updateLoanChargesPaidBy(loan, finalAccrual, feeDetails, null);
            LoanTransaction savedFinalAccrual = loanTransactionRepository.save(finalAccrual);
            loan.addLoanTransaction(savedFinalAccrual);
            journalEntryPoster.postJournalEntriesForLoanTransaction(savedFinalAccrual, false, false);
        }
    }

    private Map<String, Money> determineReceivableIncomeForeClosure(final Loan loan, final LocalDate tillDate) {
        MonetaryCurrency currency = loan.getCurrency();
        Money receivableInterest = Money.zero(currency);
        Money receivableFee = Money.zero(currency);
        Money receivablePenalty = Money.zero(currency);

        final List<TransactionPortionsForForeclosure> transactionPortions = loanTransactionRepository
                .findTransactionDataForForeclosureIncome(loan, tillDate);

        for (TransactionPortionsForForeclosure transactionPortion : transactionPortions) {
            LoanTransactionType transactionType = transactionPortion.getTransactionType();
            BigDecimal interestPortion = transactionPortion.getInterestPortion();
            BigDecimal feePortion = transactionPortion.getFeeChargesPortion();
            BigDecimal penaltyPortion = transactionPortion.getPenaltyChargesPortion();

            if (transactionType.isAccrual()) {
                receivableInterest = receivableInterest.plus(Money.of(currency, interestPortion));
                receivableFee = receivableFee.plus(Money.of(currency, feePortion));
                receivablePenalty = receivablePenalty.plus(Money.of(currency, penaltyPortion));
            } else if (transactionType.isRepayment() || transactionType.isChargePayment() || transactionType.isAccrualAdjustment()
                    || transactionType.isRepaymentFromExcessAmount()) {
                // Sweeps of the parked excess settle interest/fees/penalties exactly like repayments do.
                receivableInterest = receivableInterest.minus(Money.of(currency, interestPortion));
                receivableFee = receivableFee.minus(Money.of(currency, feePortion));
                receivablePenalty = receivablePenalty.minus(Money.of(currency, penaltyPortion));
            }

            if (receivableInterest.isLessThanZero()) {
                receivableInterest = receivableInterest.zero();
            }
            if (receivableFee.isLessThanZero()) {
                receivableFee = receivableFee.zero();
            }
            if (receivablePenalty.isLessThanZero()) {
                receivablePenalty = receivablePenalty.zero();
            }
        }

        return Map.of(Loan.INTEREST, receivableInterest, Loan.FEE, receivableFee, Loan.PENALTIES, receivablePenalty);
    }

    private void createAccrualTransactionAndUpdateChargesPaidBy(Loan loan, LocalDate foreClosureDate,
            List<LoanTransaction> newAccrualTransactions, MonetaryCurrency currency, Money interestPortion, Money feePortion,
            Money penaltyPortion, Money total, boolean includeForeclosureCharges) {
        ExternalId accrualExternalId = externalIdFactory.create();
        LoanTransaction accrualTransaction = LoanTransaction.accrueTransaction(loan, loan.getOffice(), foreClosureDate, total.getAmount(),
                interestPortion.getAmount(), feePortion.getAmount(), penaltyPortion.getAmount(), accrualExternalId);
        LocalDate fromDate = loan.getDisbursementDate();
        if (loan.getAccruedTill() != null) {
            fromDate = loan.getAccruedTill();
        }
        newAccrualTransactions.add(accrualTransaction);
        Set<LoanChargePaidBy> accrualCharges = accrualTransaction.getLoanChargesPaid();
        boolean fromDisbursement = DateUtils.isEqual(fromDate, loan.getDisbursementDate());
        for (LoanCharge loanCharge : loan.getActiveCharges()) {
            Money outstanding = loanCharge.getAmountOutstanding(currency);
            if (loanCharge.isDueAtForeclosure()) {
                if (includeForeclosureCharges) {
                    attachChargeToAccrual(accrualTransaction, loanCharge, accrualCharges, loanCharge.getAmount(currency));
                }
                continue;
            }
            boolean isDue = loanCharge.isDueInPeriod(fromDate, foreClosureDate, fromDisbursement);
            if (loanCharge.isActive() && !loanCharge.isPaid() && (isDue || loanCharge.isInstalmentFee())) {
                attachChargeToAccrual(accrualTransaction, loanCharge, accrualCharges, outstanding);
            }
        }
    }

    private void ensureAccrualTransactionMappings(final Loan loan, final boolean chargeOnDueDate) {
        final List<LoanChargePaidBy> entriesToProcess = loanChargePaidByRepository.findChargePaidByMappingsWithoutInstallmentNumber(loan);

        if (entriesToProcess.isEmpty()) {
            return;
        }

        final int firstInstallmentNumber = fetchFirstNormalInstallmentNumber(loan.getRepaymentScheduleInstallments());
        for (LoanChargePaidBy paidBy : entriesToProcess) {
            final LoanCharge loanCharge = paidBy.getLoanCharge();
            if (loanCharge == null || loanCharge.isDueAtForeclosure()) {
                continue;
            }
            final LocalDate chargeDate = (chargeOnDueDate || loanCharge.isInstalmentFee())
                    ? paidBy.getLoanTransaction().getTransactionDate()
                    : loanCharge.getDueDate();
            final LoanRepaymentScheduleInstallment installment = loan.getRepaymentScheduleInstallment(
                    i -> isInPeriod(chargeDate, i, i.getInstallmentNumber().equals(firstInstallmentNumber)));
            if (installment != null) {
                paidBy.setInstallmentNumber(installment.getInstallmentNumber());
            }
        }
    }

    private List<LoanTransaction> retrieveListOfAccrualTransactions(final Loan loan) {
        return loanTransactionRepository.findNonReversedByLoanAndTypes(loan, ACCRUAL_TYPES).stream()
                .sorted(LoanTransactionComparator.INSTANCE).collect(Collectors.toList());
    }

    private boolean isChargeOnDueDate() {
        final String chargeAccrualDateType = configurationDomainService.getAccrualDateConfigForCharge();
        return !ACCRUAL_ON_CHARGE_SUBMITTED_ON_DATE.equalsIgnoreCase(chargeAccrualDateType);
    }

    private void determineFeeDetails(Loan loan, LocalDate fromDate, LocalDate toDate, Map<String, Object> feeDetails) {
        BigDecimal fee = BigDecimal.ZERO;
        BigDecimal penalties = BigDecimal.ZERO;

        List<Integer> installments = new ArrayList<>();
        List<LoanRepaymentScheduleInstallment> repaymentSchedule = loan.getRepaymentScheduleInstallments();
        for (LoanRepaymentScheduleInstallment loanRepaymentScheduleInstallment : repaymentSchedule) {
            if (DateUtils.isAfter(loanRepaymentScheduleInstallment.getDueDate(), fromDate)
                    && !DateUtils.isAfter(loanRepaymentScheduleInstallment.getDueDate(), toDate)) {
                installments.add(loanRepaymentScheduleInstallment.getInstallmentNumber());
            }
        }

        List<LoanCharge> loanCharges = new ArrayList<>();
        List<LoanInstallmentCharge> loanInstallmentCharges = new ArrayList<>();
        for (LoanCharge loanCharge : loan.getActiveCharges()) {
            if (loanCharge.isDueAtForeclosure()) {
                continue;
            }
            boolean isDue = loanCharge.isDueInPeriod(fromDate, toDate, DateUtils.isEqual(fromDate, loan.getDisbursementDate()));
            if (isDue) {
                if (loanCharge.isPenaltyCharge() && !loanCharge.isInstalmentFee()) {
                    penalties = penalties.add(loanCharge.amount());
                    loanCharges.add(loanCharge);
                } else if (!loanCharge.isInstalmentFee()) {
                    fee = fee.add(loanCharge.amount());
                    loanCharges.add(loanCharge);
                }
            } else if (loanCharge.isInstalmentFee()) {
                for (LoanInstallmentCharge installmentCharge : loanCharge.installmentCharges()) {
                    if (installments.contains(installmentCharge.getRepaymentInstallment().getInstallmentNumber())) {
                        fee = fee.add(installmentCharge.getAmount());
                        loanInstallmentCharges.add(installmentCharge);
                    }
                }
            }
        }

        feeDetails.put(Loan.FEE, fee);
        feeDetails.put(Loan.PENALTIES, penalties);
        feeDetails.put("loanCharges", loanCharges);
        feeDetails.put("loanInstallmentCharges", loanInstallmentCharges);
    }

    private void updateLoanChargesPaidBy(Loan loan, LoanTransaction accrual, Map<String, Object> feeDetails,
            LoanRepaymentScheduleInstallment installment) {
        final RoundingMode taxRoundingMode = configurationDomainService.getTaxRoundingMode();
        @SuppressWarnings("unchecked")
        List<LoanCharge> loanCharges = (List<LoanCharge>) feeDetails.get("loanCharges");
        @SuppressWarnings("unchecked")
        List<LoanInstallmentCharge> loanInstallmentCharges = (List<LoanInstallmentCharge>) feeDetails.get("loanInstallmentCharges");
        if (loanCharges != null) {
            for (LoanCharge loanCharge : loanCharges) {
                Integer installmentNumber = null == installment ? null : installment.getInstallmentNumber();
                final LoanChargePaidBy loanChargePaidBy = new LoanChargePaidBy(accrual, loanCharge,
                        loanCharge.getAmount(loan.getCurrency()).getAmount(), installmentNumber, taxRoundingMode);
                accrual.getLoanChargesPaid().add(loanChargePaidBy);
            }
        }
        if (loanInstallmentCharges != null) {
            for (LoanInstallmentCharge loanInstallmentCharge : loanInstallmentCharges) {
                Integer installmentNumber = null == loanInstallmentCharge.getInstallment() ? null
                        : loanInstallmentCharge.getInstallment().getInstallmentNumber();
                final LoanChargePaidBy loanChargePaidBy = new LoanChargePaidBy(accrual, loanInstallmentCharge.getLoanCharge(),
                        loanInstallmentCharge.getAmount(loan.getCurrency()).getAmount(), installmentNumber, taxRoundingMode);
                accrual.getLoanChargesPaid().add(loanChargePaidBy);
            }
        }
    }

    private void reverseTransactionsAfter(final Loan loan, final Set<LoanTransactionType> types, final LocalDate effectiveDate,
            final boolean addEvent) {
        loanTransactionRepository.findNonReversedByLoanAndTypesAndAfterDate(loan, types, effectiveDate)
                .forEach(transaction -> reverseAccrual(transaction, addEvent));
    }

    private void reverseTransactionsOnOrAfter(final Loan loan, final Set<LoanTransactionType> types, final LocalDate date) {
        loanTransactionRepository.findNonReversedByLoanAndTypesAndOnOrAfterDate(loan, types, date)
                .forEach(transaction -> reverseAccrual(transaction, true));
    }

    private void reverseAccrual(final LoanTransaction transaction, final boolean addEvent) {
        transaction.reverse();
        if (addEvent) {
            journalEntryPoster.postJournalEntriesForLoanTransaction(transaction, false, false);
            final LoanTransactionBusinessEvent businessEvent = new LoanAccrualAdjustmentTransactionBusinessEvent(transaction);
            businessEventNotifierService.notifyPostBusinessEvent(businessEvent);
        }
    }

    private LocalDate getFinalAccrualTransactionDate(final Loan loan) {
        return switch (loan.getStatus()) {
            case CLOSED_OBLIGATIONS_MET -> loan.getClosedOnDate();
            case OVERPAID -> loan.getOverpaidOnDate();
            default -> throw new IllegalStateException("Unexpected value: " + loan.getStatus());
        };
    }

    public boolean isProgressiveAccrual(@NonNull Loan loan) {
        return loan.isProgressiveSchedule();
    }

    @Override
    public void convertAccrualToSuspenseForNpaLoans(@NonNull List<Long> loanIds) {
        if (loanIds == null || loanIds.isEmpty()) {
            return;
        }

        List<Throwable> errors = new ArrayList<>();

        // Process each loan in its own isolated transaction
        // This ensures that if one loan fails, others can still be processed
        boolean useIsolatedTransaction = ThreadLocalContextUtil.getActionContext() != ActionContext.COB;

        for (Long loanId : loanIds) {
            if (useIsolatedTransaction) {
                executeInIsolatedTransaction(() -> convertAccrualToSuspenseForNpaLoan(loanId),
                        e -> log.error("Failed to convert ACCRUAL to ACCRUAL_SUSPENSE for loan {}", loanId, e), errors);
            } else {
                try {
                    convertAccrualToSuspenseForNpaLoan(loanId);
                } catch (Exception e) {
                    log.error("Failed to convert ACCRUAL to ACCRUAL_SUSPENSE for loan {}", loanId, e);
                    errors.add(e);
                }
            }
        }

        if (!errors.isEmpty()) {
            log.warn("Failed to convert ACCRUAL to ACCRUAL_SUSPENSE for {} loans out of {}", errors.size(), loanIds.size());
        }
    }

    @Transactional
    private void convertAccrualToSuspenseForNpaLoan(@NonNull Long loanId) {
        try {
            Loan loan = loanRepositoryWrapper.findOneWithNotFoundDetection(loanId);

            // Set NPA flag to true and save the loan
            loan.setNpa(true);
            loanRepositoryWrapper.saveAndFlush(loan);

            // Check if ACCRUAL_SUSPENSE already exists for this loan (to avoid duplicates)
            List<LoanTransaction> existingSuspenseTransactions = loanTransactionRepository.findNonReversedByLoanAndTypes(loan,
                    Set.of(LoanTransactionType.ACCRUAL_SUSPENSE));
            if (!existingSuspenseTransactions.isEmpty()) {
                log.debug("ACCRUAL_SUSPENSE transactions already exist for loan {}, skipping", loanId);
                return;
            }

            // Find all non-reversed ACCRUAL transactions
            List<LoanTransaction> accrualTransactions = loanTransactionRepository.findNonReversedByLoanAndTypes(loan,
                    Set.of(LoanTransactionType.ACCRUAL));

            if (accrualTransactions.isEmpty()) {
                log.debug("No ACCRUAL transactions found for loan {}, skipping ACCRUAL_SUSPENSE creation", loanId);
                return;
            }

            log.debug("Processing loan {} with {} ACCRUAL transactions", loanId, accrualTransactions.size());

            // Calculate total accrued amounts from all ACCRUAL transactions
            BigDecimal totalAccruedInterest = accrualTransactions.stream().map(t -> MathUtil.nullToZero(t.getInterestPortion()))
                    .reduce(BigDecimal.ZERO, MathUtil::add);
            BigDecimal totalAccruedFee = accrualTransactions.stream().map(t -> MathUtil.nullToZero(t.getFeeChargesPortion()))
                    .reduce(BigDecimal.ZERO, MathUtil::add);
            BigDecimal totalAccruedPenalty = accrualTransactions.stream().map(t -> MathUtil.nullToZero(t.getPenaltyChargesPortion()))
                    .reduce(BigDecimal.ZERO, MathUtil::add);

            // Collect installment numbers that have accrual transactions
            Set<Integer> installmentsWithAccruals = accrualTransactions.stream()
                    .filter(t -> t.getLoanTransactionToRepaymentScheduleMappings() != null
                            && !t.getLoanTransactionToRepaymentScheduleMappings().isEmpty())
                    .flatMap(t -> t.getLoanTransactionToRepaymentScheduleMappings().stream())
                    .map(mapping -> mapping.getLoanRepaymentScheduleInstallment().getInstallmentNumber()).collect(Collectors.toSet());

            // Calculate amounts reduced by various transaction types (repayments, waivers, charge payments)
            BigDecimal interestReduced = BigDecimal.ZERO;
            BigDecimal feeReduced = BigDecimal.ZERO;
            BigDecimal penaltyReduced = BigDecimal.ZERO;

            // 1. Calculate amounts paid in repayments (via repayment schedule mappings)
            // If we can identify installments with accruals, only subtract repayments for those installments
            // Otherwise, subtract all repayments (fallback to original behavior)
            boolean filterByInstallments = !installmentsWithAccruals.isEmpty();
            for (LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
                // Only consider installments that have accrual transactions (if we can identify them)
                if (filterByInstallments && !installmentsWithAccruals.contains(installment.getInstallmentNumber())) {
                    continue;
                }
                for (LoanTransactionToRepaymentScheduleMapping mapping : installment.getLoanTransactionToRepaymentScheduleMappings()) {
                    LoanTransaction transaction = mapping.getLoanTransaction();
                    if (!transaction.isReversed() && transaction.isRepaymentLikeType()) {
                        interestReduced = MathUtil.add(interestReduced, MathUtil.nullToZero(mapping.getInterestPortion()));
                        feeReduced = MathUtil.add(feeReduced, MathUtil.nullToZero(mapping.getFeeChargesPortion()));
                        penaltyReduced = MathUtil.add(penaltyReduced, MathUtil.nullToZero(mapping.getPenaltyChargesPortion()));
                    }
                }
            }

            // 2. Calculate amounts waived and charge payments from loan transactions
            for (LoanTransaction transaction : loan.getLoanTransactions()) {
                if (transaction.isReversed()) {
                    continue;
                }

                LoanTransactionType transactionType = transaction.getTypeOf();
                if (transactionType == LoanTransactionType.WAIVE_INTEREST) {
                    interestReduced = MathUtil.add(interestReduced, MathUtil.nullToZero(transaction.getInterestPortion()));
                } else if (transactionType == LoanTransactionType.WAIVE_CHARGES || transactionType == LoanTransactionType.CHARGE_PAYMENT) {
                    feeReduced = MathUtil.add(feeReduced, MathUtil.nullToZero(transaction.getFeeChargesPortion()));
                    penaltyReduced = MathUtil.add(penaltyReduced, MathUtil.nullToZero(transaction.getPenaltyChargesPortion()));
                } else if (transactionType == LoanTransactionType.WRITEOFF) {
                    interestReduced = MathUtil.add(interestReduced, MathUtil.nullToZero(transaction.getInterestPortion()));
                    feeReduced = MathUtil.add(feeReduced, MathUtil.nullToZero(transaction.getFeeChargesPortion()));
                    penaltyReduced = MathUtil.add(penaltyReduced, MathUtil.nullToZero(transaction.getPenaltyChargesPortion()));
                }
            }

            // Calculate net outstanding amounts (total accrued - all reductions)
            BigDecimal netOutstandingInterest = MathUtil.subtractToZero(totalAccruedInterest, interestReduced);
            BigDecimal netOutstandingFee = MathUtil.subtractToZero(totalAccruedFee, feeReduced);
            BigDecimal netOutstandingPenalty = MathUtil.subtractToZero(totalAccruedPenalty, penaltyReduced);
            BigDecimal netOutstandingAmount = MathUtil.add(netOutstandingInterest, netOutstandingFee, netOutstandingPenalty);

            // Only create ACCRUAL_SUSPENSE if there's a net outstanding amount
            if (!MathUtil.isGreaterThanZero(netOutstandingAmount)) {
                log.debug(
                        "No net outstanding accrual amount for loan {} (totalAccruedInterest={}, interestReduced={}, totalAccruedFee={}, feeReduced={}, totalAccruedPenalty={}, penaltyReduced={}), skipping ACCRUAL_SUSPENSE creation",
                        loanId, totalAccruedInterest, interestReduced, totalAccruedFee, feeReduced, totalAccruedPenalty, penaltyReduced);
                return;
            }

            // Use the latest accrual transaction date for the ACCRUAL_SUSPENSE transaction
            LocalDate suspenseTransactionDate = accrualTransactions.stream().map(LoanTransaction::getTransactionDate)
                    .max(LocalDate::compareTo).orElse(DateUtils.getBusinessLocalDate());

            log.debug(
                    "Creating single ACCRUAL_SUSPENSE transaction for loan {} with net outstanding amounts: Interest={}, Fee={}, Penalty={}",
                    loanId, netOutstandingInterest, netOutstandingFee, netOutstandingPenalty);

            // Create a single ACCRUAL_SUSPENSE transaction with net outstanding amounts
            LoanTransaction suspenseTransaction = LoanTransaction.accrueSuspenseTransaction(loan, loan.getOffice(), suspenseTransactionDate,
                    netOutstandingAmount, netOutstandingInterest, netOutstandingFee, netOutstandingPenalty, externalIdFactory.create());

            LoanTransaction savedSuspenseTransaction = loanTransactionRepository.save(suspenseTransaction);
            loanTransactionRepository.flush();
            loan.addLoanTransaction(savedSuspenseTransaction);

            // Post journal entries
            journalEntryPoster.postJournalEntriesForLoanTransaction(savedSuspenseTransaction, false, false);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanAccrualTransactionCreatedBusinessEvent(savedSuspenseTransaction));

            log.debug("Successfully created single ACCRUAL_SUSPENSE transaction for loan {} with net outstanding amount {}", loanId,
                    netOutstandingAmount);
        } catch (Exception e) {
            log.error("Failed to convert ACCRUAL to ACCRUAL_SUSPENSE for loan {}", loanId, e);
            throw e; // Re-throw to trigger transaction rollback for this loan only
        }
    }

    @Override
    public void reverseAccrualSuspenseForNonNpaLoans(@NonNull List<Long> loanIds) {
        if (loanIds == null || loanIds.isEmpty()) {
            return;
        }

        log.info("Starting to reverse ACCRUAL_SUSPENSE for {} loans", loanIds.size());
        List<Throwable> errors = new ArrayList<>();

        // Process each loan in its own isolated transaction
        // This ensures that if one loan fails, others can still be processed
        boolean useIsolatedTransaction = ThreadLocalContextUtil.getActionContext() != ActionContext.COB;

        for (Long loanId : loanIds) {
            if (useIsolatedTransaction) {
                executeInIsolatedTransaction(() -> reverseAccrualSuspenseForNonNpaLoan(loanId),
                        e -> log.error("Failed to reverse ACCRUAL_SUSPENSE for loan {}", loanId, e), errors);
            } else {
                try {
                    reverseAccrualSuspenseForNonNpaLoan(loanId);
                } catch (Exception e) {
                    log.error("Failed to reverse ACCRUAL_SUSPENSE for loan {}", loanId, e);
                    errors.add(e);
                }
            }
        }

        if (!errors.isEmpty()) {
            log.warn("Failed to reverse ACCRUAL_SUSPENSE for {} loans out of {}", errors.size(), loanIds.size());
        }
        log.info("Completed reversing ACCRUAL_SUSPENSE for {} loans", loanIds.size());
    }

    @Transactional
    private void reverseAccrualSuspenseForNonNpaLoan(@NonNull Long loanId) {
        Loan loan = loanRepositoryWrapper.findOneWithNotFoundDetection(loanId);

        // Set NPA flag to false and save the loan
        loan.setNpa(false);
        loanRepositoryWrapper.saveAndFlush(loan);
        // Calculate net ACCRUAL_SUSPENSE balance (ACCRUAL_SUSPENSE - ACCRUAL_SUSPENSE_REVERSE)
        BigDecimal netSuspenseInterest = BigDecimal.ZERO;
        BigDecimal netSuspenseFee = BigDecimal.ZERO;
        BigDecimal netSuspensePenalty = BigDecimal.ZERO;

        for (LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isNotReversed()) {
                LoanTransactionType type = transaction.getTypeOf();
                if (type.equals(ACCRUAL_SUSPENSE)) {
                    netSuspenseInterest = netSuspenseInterest.add(MathUtil.nullToZero(transaction.getInterestPortion()));
                    netSuspenseFee = netSuspenseFee.add(MathUtil.nullToZero(transaction.getFeeChargesPortion()));
                    netSuspensePenalty = netSuspensePenalty.add(MathUtil.nullToZero(transaction.getPenaltyChargesPortion()));
                } else if (type.equals(ACCRUAL_SUSPENSE_REVERSE)) {
                    netSuspenseInterest = netSuspenseInterest.subtract(MathUtil.nullToZero(transaction.getInterestPortion()));
                    netSuspenseFee = netSuspenseFee.subtract(MathUtil.nullToZero(transaction.getFeeChargesPortion()));
                    netSuspensePenalty = netSuspensePenalty.subtract(MathUtil.nullToZero(transaction.getPenaltyChargesPortion()));
                }
            }
        }

        // Only create reverse transaction if there's a remaining balance
        if (MathUtil.isGreaterThanZero(netSuspenseInterest) || MathUtil.isGreaterThanZero(netSuspenseFee)
                || MathUtil.isGreaterThanZero(netSuspensePenalty)) {
            BigDecimal totalAmount = MathUtil.add(netSuspenseInterest, netSuspenseFee, netSuspensePenalty);
            LocalDate transactionDate = DateUtils.getBusinessLocalDate();

            LoanTransaction reverseTransaction = LoanTransaction.accrualSuspenseReverseTransaction(loan, loan.getOffice(), transactionDate,
                    totalAmount, netSuspenseInterest, netSuspenseFee, netSuspensePenalty, externalIdFactory.create());

            LoanTransaction savedReverseTransaction = loanTransactionRepository.save(reverseTransaction);
            loanTransactionRepository.flush();
            loan.addLoanTransaction(savedReverseTransaction);

            journalEntryPoster.postJournalEntriesForLoanTransaction(savedReverseTransaction, false, false);
            final LoanTransactionBusinessEvent businessEvent = new LoanAccrualTransactionCreatedBusinessEvent(savedReverseTransaction);
            businessEventNotifierService.notifyPostBusinessEvent(businessEvent);

            log.debug(
                    "Created ACCRUAL_SUSPENSE_REVERSE transaction for remaining suspense balance (interest={}, fee={}, penalty={}) for loan {}",
                    netSuspenseInterest, netSuspenseFee, netSuspensePenalty, loanId);
        } else {
            log.debug("No remaining ACCRUAL_SUSPENSE balance to reverse for loan {}", loanId);
        }
    }

    /**
     * Executes a task in an isolated transaction with REQUIRES_NEW propagation. This ensures that if the task fails, it
     * doesn't affect other transactions.
     *
     * @param task
     *            The task to execute
     * @param errorLogger
     *            A consumer that logs the error (receives the exception)
     * @param errors
     *            List to collect errors
     */
    private void executeInIsolatedTransaction(@NonNull Runnable task, @NonNull Consumer<Exception> errorLogger,
            @NonNull List<Throwable> errors) {
        try {
            TransactionTemplate isolatedTransactionTemplate = new TransactionTemplate(transactionTemplate.getTransactionManager());
            isolatedTransactionTemplate.setPropagationBehavior(PROPAGATION_REQUIRES_NEW);
            isolatedTransactionTemplate.execute(new TransactionCallbackWithoutResult() {

                @Override
                protected void doInTransactionWithoutResult(@NonNull org.springframework.transaction.TransactionStatus status) {
                    task.run();
                }
            });
        } catch (Exception e) {
            errorLogger.accept(e);
            errors.add(e);
        }
    }
}
