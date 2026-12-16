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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.loanaccount.data.TransactionMetaData;
import org.apache.fineract.portfolio.loanaccount.service.LoanAssembler;
import org.apache.fineract.portfolio.loanaccount.service.LoanOverduePenaltyPreTransactionEventService;
import org.apache.fineract.portfolio.loanaccount.service.LoanRefundService;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Sizing and dating of the sweeps that settle installments from the parked excess pool: the shared sizing used by the
 * nightly job, the due-date sweeps posted after a back-dated repayment (with the penalty reconcile before each) and
 * after an undone refund of parked excess (the same due dates; a past one only where the penalties can be reconciled,
 * and the reconcile only when a penalty is there to remove), and the date of the sweep that reclassifies the pool on
 * payoff. Schedule: two installments of 3,120 due 02-01 and 03-01; business date 03-05. The back-dating check
 * (enforce-loan-transaction-not-before-last-user-transaction) is enforced unless a test turns it off.
 */
class LoanAccountDomainServiceJpaExcessParkingTest {

    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("INR", 2, 1);
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = Mockito.mockStatic(MoneyHelper.class);
    private static final LocalDate DUE_1 = LocalDate.of(2027, 2, 1);
    private static final LocalDate DUE_2 = LocalDate.of(2027, 3, 1);
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2027, 3, 5);
    private static final LocalDate BEFORE_DUE_1 = LocalDate.of(2027, 1, 20);
    private static final BigDecimal EMI = BigDecimal.valueOf(3120);

    private final AtomicReference<BigDecimal> pool = new AtomicReference<>();
    private LoanAccountDomainServiceJpa service;
    private LoanOverduePenaltyPreTransactionEventService penaltyService;
    private ConfigurationDomainService configurationDomainService;
    private Loan loan;
    private LoanProductRelatedDetail detail;
    private List<LoanRepaymentScheduleInstallment> installments;

    @BeforeAll
    static void init() {
        MONEY_HELPER.when(MoneyHelper::getMathContext).thenReturn(new MathContext(12, RoundingMode.HALF_EVEN));
        MONEY_HELPER.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
    }

    @AfterAll
    static void destruct() {
        MONEY_HELPER.close();
    }

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        ThreadLocalContextUtil.setActionContext(ActionContext.DEFAULT);
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, BUSINESS_DATE)));

        loan = Mockito.mock(Loan.class);
        detail = Mockito.mock(LoanProductRelatedDetail.class);
        lenient().when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        lenient().when(loan.getLoanProductRelatedDetail()).thenReturn(detail);
        lenient().when(loan.getCurrency()).thenReturn(CURRENCY);
        lenient().when(loan.getStatus()).thenReturn(LoanStatus.ACTIVE);
        lenient().when(loan.getTotalExcessPaymentAmount()).thenAnswer(invocation -> pool.get());
        lenient().when(loan.parkedExcessFromTransactions()).thenAnswer(invocation -> pool.get());
        installments = new ArrayList<>(List.of(installment(1, LocalDate.of(2027, 1, 1), DUE_1), installment(2, DUE_1, DUE_2)));
        lenient().when(loan.getRepaymentScheduleInstallments()).thenReturn(installments);

        service = Mockito.mock(LoanAccountDomainServiceJpa.class, Mockito.CALLS_REAL_METHODS);
        final ExternalIdFactory externalIdFactory = Mockito.mock(ExternalIdFactory.class);
        lenient().when(externalIdFactory.create()).thenReturn(ExternalId.empty());
        setField("externalIdFactory", externalIdFactory);
        penaltyService = Mockito.mock(LoanOverduePenaltyPreTransactionEventService.class);
        @SuppressWarnings("unchecked")
        final ObjectProvider<LoanOverduePenaltyPreTransactionEventService> provider = Mockito.mock(ObjectProvider.class);
        lenient().when(provider.getIfAvailable()).thenReturn(penaltyService);
        lenient().when(penaltyService.isOverduePenaltyReconcileEnabled(any())).thenReturn(true);
        setField("overduePenaltyEventServiceProvider", provider);
        configurationDomainService = Mockito.mock(ConfigurationDomainService.class);
        lenient().when(configurationDomainService.isEnforceLoanTransactionNotBeforeLastUserTransactionEnabled()).thenReturn(true);
        setField("configurationDomainService", configurationDomainService);

        // A posted sweep pays what is due on its date from the pool, like the processor does.
        lenient().doAnswer(invocation -> {
            final LocalDate date = invocation.getArgument(2);
            Money remaining = Money.of(CURRENCY, invocation.getArgument(3));
            for (final LoanRepaymentScheduleInstallment installment : installments) {
                if (!installment.getDueDate().isAfter(date) && remaining.isGreaterThanZero()) {
                    final Money interest = smaller(installment.getInterestOutstanding(CURRENCY), remaining);
                    installment.payInterestComponent(date, interest);
                    remaining = remaining.minus(interest);
                    final Money principal = smaller(installment.getPrincipalOutstanding(CURRENCY), remaining);
                    installment.payPrincipalComponent(date, principal);
                    remaining = remaining.minus(principal);
                    installment.updateObligationsMet(CURRENCY, date);
                }
            }
            pool.set(pool.get().subtract((BigDecimal) invocation.getArgument(3)));
            return null;
        }).when(service).makeRepayment(any(), any(), any(), any(), any(), any(), any(), anyBoolean(), any(), anyBoolean(), any(), any(),
                anyBoolean());
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void sweepIsSizedToWhatIsDueWhileALaterInstallmentIsOpen() {
        pool.set(BigDecimal.valueOf(5000));

        service.sweepParkedExcessDueOn(loan, DUE_1, "Auto Payment");

        verifySweep(times(1), DUE_1, EMI);
        verifySweepCount(1);
    }

    @Test
    void sweepDrawsTheWholePoolWhenNothingIsOpenAfterTheDueInstallments() {
        pool.set(BigDecimal.valueOf(7000));

        service.sweepParkedExcessDueOn(loan, DUE_2, "Auto Payment");

        // Both installments are due (6,240) and nothing is open beyond them: the whole pool (7,000) goes in, the
        // surplus
        // becomes the sweep's overpayment instead of staying parked on a paid-off loan.
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(7000));
        verifySweepCount(1);
    }

    @Test
    void sweepIsCappedByThePool() {
        pool.set(BigDecimal.valueOf(1000));

        service.sweepParkedExcessDueOn(loan, DUE_1, "Auto Payment");

        verifySweep(times(1), DUE_1, BigDecimal.valueOf(1000));
        verifySweepCount(1);
    }

    @Test
    void backDatedRepaymentSettlesEachMissedDueDateOnTimeAfterReconcilingPenalties() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 1, 30));

        service.settleParkedExcessForDueDatesFrom(loan, LocalDate.of(2027, 1, 31), true);

        final InOrder inOrder = Mockito.inOrder(penaltyService, service);
        inOrder.verify(penaltyService).reconcileOverduePenaltiesUpToDate(loan, DUE_1);
        inOrder.verify(service).makeRepayment(eq(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT), eq(loan), eq(DUE_1),
                argThat(amount -> amount.compareTo(EMI) == 0), any(), any(), any(), anyBoolean(), any(), anyBoolean(), any(), any(),
                anyBoolean());
        inOrder.verify(penaltyService).reconcileOverduePenaltiesUpToDate(loan, DUE_2);
        inOrder.verify(service).makeRepayment(eq(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT), eq(loan), eq(DUE_2),
                argThat(amount -> amount.compareTo(EMI) == 0), any(), any(), any(), anyBoolean(), any(), anyBoolean(), any(), any(),
                anyBoolean());
        verifySweepCount(2);
    }

    @Test
    void dueDatesBeforeTheLatestUserTransactionAreLeftToTheNightlyJob() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 2, 10));

        service.settleParkedExcessForDueDatesFrom(loan, LocalDate.of(2027, 1, 31), true);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(loan, DUE_1);
        verifySweep(never(), DUE_1, EMI);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(6240));
        verifySweepCount(1);
    }

    @Test
    void afterAChargeIsAddedTheDueDateIsSettledWithoutReconcilingPenalties() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 1, 10));

        service.settleParkedExcessForDueDatesFrom(loan, DUE_1, false);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweep(times(1), DUE_1, EMI);
    }

    @Test
    void whereBackDatingIsAllowedABackDatedRepaymentSettlesDueDatesBeforeLaterTransactions() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(configurationDomainService.isEnforceLoanTransactionNotBeforeLastUserTransactionEnabled()).thenReturn(false);
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 2, 10));

        service.settleParkedExcessForDueDatesFrom(loan, LocalDate.of(2027, 1, 31), true);

        final InOrder inOrder = Mockito.inOrder(penaltyService, service);
        inOrder.verify(penaltyService).reconcileOverduePenaltiesUpToDate(loan, DUE_1);
        inOrder.verify(service).makeRepayment(eq(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT), eq(loan), eq(DUE_1),
                argThat(amount -> amount.compareTo(EMI) == 0), any(), any(), any(), anyBoolean(), any(), anyBoolean(), any(), any(),
                anyBoolean());
        verifySweep(times(1), DUE_2, EMI);
        verifySweepCount(2);
    }

    @Test
    void whereBackDatingIsAllowedAChargeStillLeavesDueDatesBeforeLaterTransactionsToTheNightlyJob() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(configurationDomainService.isEnforceLoanTransactionNotBeforeLastUserTransactionEnabled()).thenReturn(false);
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 2, 10));

        service.settleParkedExcessForDueDatesFrom(loan, DUE_1, false);

        verifySweep(never(), DUE_1, EMI);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(6240));
        verifySweepCount(1);
    }

    @Test
    void whereBackDatingIsAllowedADueDateBeforeALaterChargeRefundIsLeftToTheNightlyJob() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(configurationDomainService.isEnforceLoanTransactionNotBeforeLastUserTransactionEnabled()).thenReturn(false);
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 1, 30));
        // A repayment-type transaction cannot be dated before a charge refund: the sweep for 02-01 would be refused.
        final LoanTransaction chargeRefund = Mockito.mock(LoanTransaction.class);
        lenient().when(chargeRefund.isChargeRefund()).thenReturn(true);
        lenient().when(chargeRefund.getTransactionDate()).thenReturn(LocalDate.of(2027, 2, 10));
        lenient().when(loan.getLoanTransactions()).thenReturn(List.of(chargeRefund));

        service.settleParkedExcessForDueDatesFrom(loan, LocalDate.of(2027, 1, 31), true);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(loan, DUE_1);
        verifySweep(never(), DUE_1, EMI);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(6240));
        verifySweepCount(1);
    }

    @Test
    void missedDueDatesAreSweptOnThoseDatesWithoutAReconcileWhenNoPenaltyFollows() {
        pool.set(BigDecimal.valueOf(6240));

        service.settleMissedParkedExcessDueDates(loan, BUSINESS_DATE);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweep(times(1), DUE_1, EMI);
        verifySweep(times(1), DUE_2, EMI);
        verifySweepCount(2);
    }

    @Test
    void aPenaltyLeviedAfterAMissedDueDateIsReconciledBeforeItsSweep() {
        pool.set(BigDecimal.valueOf(6240));
        final LoanCharge penalty = Mockito.mock(LoanCharge.class);
        lenient().when(penalty.isActive()).thenReturn(true);
        lenient().when(penalty.isOverdueInstallmentCharge()).thenReturn(true);
        lenient().when(penalty.getDueLocalDate()).thenReturn(LocalDate.of(2027, 2, 5));
        lenient().when(loan.getLoanCharges()).thenReturn(Set.of(penalty));

        service.settleMissedParkedExcessDueDates(loan, BUSINESS_DATE);

        final InOrder inOrder = Mockito.inOrder(penaltyService, service);
        inOrder.verify(penaltyService).reconcileOverduePenaltiesUpToDate(loan, DUE_1);
        inOrder.verify(service).makeRepayment(eq(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT), eq(loan), eq(DUE_1),
                argThat(amount -> amount.compareTo(EMI) == 0), any(), any(), any(), anyBoolean(), any(), anyBoolean(), any(), any(),
                anyBoolean());
        // The 02-05 penalty is not dated after 03-01: no reconcile before that sweep.
        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(loan, DUE_2);
        verifySweepCount(2);
    }

    @Test
    void aDueDateOnOrBeforeTheLatestSweepIsNotMissed() {
        pool.set(BigDecimal.valueOf(6240));
        // Swept on 02-01, then reopened (e.g. a charge added later): left to the run-date sweep.
        final LoanTransaction sweep = Mockito.mock(LoanTransaction.class);
        lenient().when(sweep.isRepaymentFromExcessAmount()).thenReturn(true);
        lenient().when(sweep.isNotReversed()).thenReturn(true);
        lenient().when(sweep.getTransactionDate()).thenReturn(DUE_1);
        lenient().when(loan.getLoanTransactions()).thenReturn(List.of(sweep));

        service.settleMissedParkedExcessDueDates(loan, BUSINESS_DATE);

        verifySweep(never(), DUE_1, EMI);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(6240));
        verifySweepCount(1);
    }

    @Test
    void theRunDateItselfIsLeftToTheRunDateSweep() {
        pool.set(BigDecimal.valueOf(6240));

        service.settleMissedParkedExcessDueDates(loan, DUE_2);

        verifySweep(times(1), DUE_1, EMI);
        verifySweepCount(1);
    }

    @Test
    void noMissedDateSettlementForAnNpaLoanOrWithoutThePenaltyReconcile() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(loan.isNpa()).thenReturn(true);
        service.settleMissedParkedExcessDueDates(loan, BUSINESS_DATE);

        lenient().when(loan.isNpa()).thenReturn(false);
        lenient().when(penaltyService.isOverduePenaltyReconcileEnabled(any())).thenReturn(false);
        service.settleMissedParkedExcessDueDates(loan, BUSINESS_DATE);

        verifySweepCount(0);
    }

    @Test
    void aMissedDueDateBeforeTheLatestUserTransactionIsLeftWhileTheCheckIsEnforced() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 2, 10));

        service.settleMissedParkedExcessDueDates(loan, BUSINESS_DATE);

        verifySweep(never(), DUE_1, EMI);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(6240));
        verifySweepCount(1);
    }

    @Test
    void anUndoneRefundSettlesADueDateItsSweepLeftShortAfterReconcilingThePenalties() {
        // The undo has put 5,000 back. With the refund out, the sweep on 02-01 paid 1,000 of 3,120 and a penalty
        // followed on 02-05. The nightly job would not count 02-01 as missed: a sweep was posted on it.
        pool.set(BigDecimal.valueOf(5000));
        installmentOneSweptShortOnItsDueDate();
        activePenaltyDated(LocalDate.of(2027, 2, 5));

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        final InOrder inOrder = Mockito.inOrder(penaltyService, service);
        inOrder.verify(penaltyService).reconcileOverduePenaltiesUpToDate(loan, DUE_1);
        inOrder.verify(service).makeRepayment(eq(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT), eq(loan), eq(DUE_1),
                argThat(amount -> amount.compareTo(BigDecimal.valueOf(2120)) == 0), any(), any(), any(), anyBoolean(), any(), anyBoolean(),
                any(), any(), anyBoolean());
        // The 02-05 penalty is not dated after 03-01: no reconcile before that sweep.
        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(loan, DUE_2);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(2880));
        verifySweepCount(2);
    }

    @Test
    void anUndoneRefundSettlesTheDueDateWithoutAReconcileWhenNoPenaltyFollowsIt() {
        pool.set(BigDecimal.valueOf(5000));
        installmentOneSweptShortOnItsDueDate();

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        // Nothing to remove, and the reconcile would reverse every accrual dated after the due date.
        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweep(times(1), DUE_1, BigDecimal.valueOf(2120));
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(2880));
        verifySweepCount(2);
    }

    @Test
    void anUndoneRefundLeavesThePastDueDatesToTheNightlyJobOnAnNpaLoan() {
        pool.set(BigDecimal.valueOf(5000));
        installmentOneSweptShortOnItsDueDate();
        activePenaltyDated(LocalDate.of(2027, 2, 5));
        // The reconcile that goes with a sweep on a past due date levies what the penalty job skips on an NPA loan.
        lenient().when(loan.isNpa()).thenReturn(true);

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweepCount(0);
    }

    @Test
    void anUndoneRefundLeavesThePastDueDatesToTheNightlyJobWithoutThePenaltyReconcile() {
        pool.set(BigDecimal.valueOf(5000));
        installmentOneSweptShortOnItsDueDate();
        activePenaltyDated(LocalDate.of(2027, 2, 5));
        // Dated on the due date, the sweep would show the installment met on time while its penalties stay.
        lenient().when(penaltyService.isOverduePenaltyReconcileEnabled(any())).thenReturn(false);

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweepCount(0);
    }

    @Test
    void anUndoneRefundLeavesThePastDueDatesToTheNightlyJobWhereThePenaltyServiceIsAbsent() throws ReflectiveOperationException {
        pool.set(BigDecimal.valueOf(5000));
        installmentOneSweptShortOnItsDueDate();
        activePenaltyDated(LocalDate.of(2027, 2, 5));
        @SuppressWarnings("unchecked")
        final ObjectProvider<LoanOverduePenaltyPreTransactionEventService> noPenaltyService = Mockito.mock(ObjectProvider.class);
        setField("overduePenaltyEventServiceProvider", noPenaltyService);

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        verifySweepCount(0);
    }

    @Test
    void withoutThePenaltyReconcileAnUndoneRefundStillSettlesTheBusinessDatesOwnDueDate() {
        pool.set(BigDecimal.valueOf(6240));
        businessDate(DUE_2);
        lenient().when(penaltyService.isOverduePenaltyReconcileEnabled(any())).thenReturn(false);

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        // Nothing is dated on 02-01. Today's sweep needs no reconcile.
        // Like the job's run-date sweep, it pays all that is due by today.
        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweep(never(), DUE_1, EMI);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(6240));
        verifySweepCount(1);
    }

    @Test
    void onAnNpaLoanAnUndoneRefundStillSettlesTheBusinessDatesOwnDueDate() {
        pool.set(BigDecimal.valueOf(6240));
        businessDate(DUE_2);
        lenient().when(loan.isNpa()).thenReturn(true);
        activePenaltyDated(LocalDate.of(2027, 2, 5));

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweep(never(), DUE_1, EMI);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(6240));
        verifySweepCount(1);
    }

    @Test
    void anUndoneRefundSettlesAnOlderInstallmentThatIsOpenAgainOnTheNextDueDateAfterTheRefund() {
        // Installment 1 was paid before the refund of 02-10 and is open again (a payment on it was reversed since);
        // installment 2 was paid by the customer. As after a back-dated repayment, the sweep on a due date pays all
        // that is open by then.
        pool.set(BigDecimal.valueOf(3120));
        final LoanRepaymentScheduleInstallment second = installments.get(1);
        second.payInterestComponent(DUE_2, second.getInterestOutstanding(CURRENCY));
        second.payPrincipalComponent(DUE_2, second.getPrincipalOutstanding(CURRENCY));
        second.updateObligationsMet(CURRENCY, DUE_2);

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, LocalDate.of(2027, 2, 10));

        verifySweep(times(1), DUE_2, EMI);
        verifySweepCount(1);
    }

    @Test
    void anUndoneRefundAlsoSettlesTheBusinessDatesOwnDueDate() {
        pool.set(BigDecimal.valueOf(6240));
        businessDate(DUE_2);

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        // The job's run for 03-01 may be over: left to the next run, installment 2 would be paid a day late. It is
        // swept dated today, which needs no reconcile.
        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweep(times(1), DUE_1, EMI);
        verifySweep(times(1), DUE_2, EMI);
        verifySweepCount(2);
    }

    @Test
    void anUndoneRefundSettlesNoDueDateUpToTheRefundDateOrAfterTheBusinessDate() {
        pool.set(BigDecimal.valueOf(6240));
        businessDate(LocalDate.of(2027, 2, 20));

        // 02-01 is not after the refund, and 03-01 is not due yet.
        service.settleParkedExcessDueDatesAfterRefundUndo(loan, DUE_1);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweepCount(0);
    }

    @Test
    void anUndoneRefundLeavesADueDateBeforeTheLatestUserTransactionWhileTheCheckIsEnforced() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 2, 10));

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        verifySweep(never(), DUE_1, EMI);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(6240));
        verifySweepCount(1);
    }

    @Test
    void whereBackDatingIsAllowedAnUndoneRefundSettlesADueDateBeforeLaterTransactions() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(configurationDomainService.isEnforceLoanTransactionNotBeforeLastUserTransactionEnabled()).thenReturn(false);
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 2, 10));

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        verifySweep(times(1), DUE_1, EMI);
        verifySweep(times(1), DUE_2, EMI);
        verifySweepCount(2);
    }

    @Test
    void anUndoneRefundOnALoanThatIsNoLongerActiveSettlesNothing() {
        // Undone on a loan closed by payoff: the returned money is moved to overpayment by the nightly job.
        pool.set(BigDecimal.valueOf(5000));
        installmentOneSweptShortOnItsDueDate();
        lenient().when(loan.getStatus()).thenReturn(LoanStatus.CLOSED_OBLIGATIONS_MET);

        service.settleParkedExcessDueDatesAfterRefundUndo(loan, BEFORE_DUE_1);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweepCount(0);
    }

    @Test
    void aSweepThatDoesNotReduceThePoolIsNotPostedAgain() {
        pool.set(BigDecimal.valueOf(5000));
        // The sweep applies nothing: no installment is paid and the pool is unchanged.
        Mockito.doReturn(null).when(service).makeRepayment(any(), any(), any(), any(), any(), any(), any(), anyBoolean(), any(),
                anyBoolean(), any(), any(), anyBoolean());

        service.sweepParkedExcessDueOn(loan, DUE_2, "Auto Payment");

        verifySweepCount(1);
    }

    @Test
    void aBackDatedPayoffReclassifiesThePoolOnTheLoansLatestTransactionDate() {
        pool.set(BigDecimal.valueOf(500));
        payOffSchedule();
        // Paid off by a transaction dated 02-20 while a later one is dated 03-01: dated 02-20, the sweep would replay
        // before that one, with installment 2 still open.
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(DUE_2);

        service.reclassifyParkedExcessOnPayoff(loan, transactionDated(LocalDate.of(2027, 2, 20)), null);

        verifySweep(times(1), DUE_2, BigDecimal.valueOf(500));
        verifySweepCount(1);
    }

    @Test
    void aPayoffThatIsTheLatestTransactionReclassifiesThePoolOnItsOwnDate() {
        pool.set(BigDecimal.valueOf(500));
        payOffSchedule();
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(BUSINESS_DATE);

        service.reclassifyParkedExcessOnPayoff(loan, transactionDated(BUSINESS_DATE), null);

        verifySweep(times(1), BUSINESS_DATE, BigDecimal.valueOf(500));
        verifySweepCount(1);
    }

    @Test
    void aBackDatedRepaymentSweepsTheDueDatesAfterItsOwnDate() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 1, 25));

        service.settleParkedExcessAfterRepayment(loan, repaymentDated(LocalDate.of(2027, 1, 25)), null);

        final InOrder inOrder = Mockito.inOrder(penaltyService, service);
        inOrder.verify(penaltyService).reconcileOverduePenaltiesUpToDate(loan, DUE_1);
        inOrder.verify(service).makeRepayment(eq(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT), eq(loan), eq(DUE_1),
                argThat(amount -> amount.compareTo(EMI) == 0), any(), any(), any(), anyBoolean(), any(), anyBoolean(), any(), any(),
                anyBoolean());
        inOrder.verify(penaltyService).reconcileOverduePenaltiesUpToDate(loan, DUE_2);
        verifySweep(times(1), DUE_2, EMI);
        // The two due-date sweeps emptied the pool, so the payoff step that follows has nothing left to move.
        verifySweepCount(2);
    }

    @Test
    void aRepaymentDatedOnADueDateLeavesThatDueDateToItself() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(DUE_1);

        service.settleParkedExcessAfterRepayment(loan, repaymentDated(DUE_1), null);

        // The repayment itself pays what is due on its own date; only later due dates are swept.
        verifySweep(never(), DUE_1, EMI);
        verifySweep(times(1), DUE_2, BigDecimal.valueOf(6240));
        verifySweepCount(1);
    }

    @Test
    void aRepaymentDatedTodaySweepsNoDueDateAndReclassifiesThePoolOnPayoff() {
        pool.set(BigDecimal.valueOf(500));
        payOffSchedule();
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(BUSINESS_DATE);

        service.settleParkedExcessAfterRepayment(loan, repaymentDated(BUSINESS_DATE), null);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweep(times(1), BUSINESS_DATE, BigDecimal.valueOf(500));
        verifySweepCount(1);
    }

    @Test
    void aBackDatedTransactionThatIsNotARepaymentSweepsNoDueDate() {
        pool.set(BigDecimal.valueOf(6240));
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(LocalDate.of(2027, 1, 25));

        // Only a repayment parks, so only a repayment can have brought money for the due dates that followed it.
        service.settleParkedExcessAfterRepayment(loan, transactionDated(LocalDate.of(2027, 1, 25)), null);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweepCount(0);
    }

    @Test
    void nothingIsPostedWithoutAPoolOrWithoutParking() {
        pool.set(null);
        service.settleParkedExcessForDueDatesFrom(loan, LocalDate.of(2027, 1, 31), true);

        pool.set(BigDecimal.valueOf(6240));
        lenient().when(detail.isEnableExcessPaymentParking()).thenReturn(false);
        service.settleParkedExcessForDueDatesFrom(loan, LocalDate.of(2027, 1, 31), true);

        verify(penaltyService, never()).reconcileOverduePenaltiesUpToDate(any(), any());
        verifySweepCount(0);
    }

    @Test
    void refundOfParkedExcessIsRefusedOnALoanWithoutParking() {
        businessDate(BEFORE_DUE_1);
        pool.set(BigDecimal.valueOf(5000));
        lenient().when(detail.isEnableExcessPaymentParking()).thenReturn(false);

        assertRefundRefused("error.msg.loan.refund.excess.parking.not.enabled", BEFORE_DUE_1, BigDecimal.valueOf(1000));
    }

    @Test
    void refundOfParkedExcessMustBeDatedOnTheBusinessDate() {
        businessDate(BEFORE_DUE_1);
        pool.set(BigDecimal.valueOf(5000));

        assertRefundRefused("error.msg.loan.refund.excess.date.must.be.business.date", BEFORE_DUE_1.minusDays(1), BigDecimal.valueOf(1000));
        assertRefundRefused("error.msg.loan.refund.excess.date.must.be.business.date", BEFORE_DUE_1.plusDays(1), BigDecimal.valueOf(1000));
    }

    @Test
    void refundOfParkedExcessNeedsAnActiveLoan() {
        businessDate(BEFORE_DUE_1);
        pool.set(BigDecimal.valueOf(5000));

        lenient().when(loan.getStatus()).thenReturn(LoanStatus.OVERPAID);
        final GeneralPlatformDomainRuleException overpaid = assertRefundRefused("error.msg.loan.refund.excess.loan.not.active",
                BEFORE_DUE_1, BigDecimal.valueOf(1000));
        assertTrue(overpaid.getDefaultUserMessage().contains("credit balance refund"), overpaid.getDefaultUserMessage());

        lenient().when(loan.getStatus()).thenReturn(LoanStatus.CLOSED_OBLIGATIONS_MET);
        final GeneralPlatformDomainRuleException closed = assertRefundRefused("error.msg.loan.refund.excess.loan.not.active", BEFORE_DUE_1,
                BigDecimal.valueOf(1000));
        assertFalse(closed.getDefaultUserMessage().contains("credit balance refund"), closed.getDefaultUserMessage());
    }

    @Test
    void refundOfParkedExcessNeedsSomethingParked() {
        businessDate(BEFORE_DUE_1);

        pool.set(null);
        assertRefundRefused("error.msg.loan.refund.no.parked.excess", BEFORE_DUE_1, BigDecimal.valueOf(1000));

        pool.set(BigDecimal.ZERO);
        assertRefundRefused("error.msg.loan.refund.no.parked.excess", BEFORE_DUE_1, BigDecimal.valueOf(1000));
    }

    @Test
    void refundOfParkedExcessIsRefusedWhenTheStoredAmountDiffersFromTheTransactions() {
        businessDate(BEFORE_DUE_1);
        pool.set(BigDecimal.valueOf(1000));
        lenient().when(loan.parkedExcessFromTransactions()).thenReturn(BigDecimal.valueOf(600));

        // Also an amount both figures would cover: the loan has to be corrected first.
        final GeneralPlatformDomainRuleException exception = assertRefundRefused("error.msg.loan.refund.excess.parked.amount.mismatch",
                BEFORE_DUE_1, BigDecimal.valueOf(500));

        assertTrue(exception.getDefaultUserMessage().contains("1000"), exception.getDefaultUserMessage());
        assertTrue(exception.getDefaultUserMessage().contains("600"), exception.getDefaultUserMessage());
    }

    @Test
    void refundOfParkedExcessIsRefusedWhileAnInstallmentIsOverdue() {
        // Business date 03-05 with both installments unpaid: the nightly job has not applied the parked money yet.
        pool.set(BigDecimal.valueOf(9000));

        final GeneralPlatformDomainRuleException exception = assertRefundRefused("error.msg.loan.refund.excess.installment.overdue",
                BUSINESS_DATE, BigDecimal.valueOf(1000));

        assertTrue(exception.getDefaultUserMessage().contains("2027-02-01"), exception.getDefaultUserMessage());
        assertTrue(exception.getDefaultUserMessage().contains("Loan Payment From Excess Amount"), exception.getDefaultUserMessage());
    }

    @Test
    void refundOfParkedExcessKeepsBackWhatIsDueToday() {
        // 03-01: installment 1 is settled, installment 2 (3,120) is due today and not swept yet. Of 5,000 parked,
        // 1,880 is refundable.
        businessDate(DUE_2);
        final LoanRepaymentScheduleInstallment first = installments.get(0);
        first.payInterestComponent(DUE_1, first.getInterestOutstanding(CURRENCY));
        first.payPrincipalComponent(DUE_1, first.getPrincipalOutstanding(CURRENCY));
        first.updateObligationsMet(CURRENCY, DUE_1);
        pool.set(BigDecimal.valueOf(5000));

        final GeneralPlatformDomainRuleException exception = assertRefundRefused("error.msg.loan.refund.exceeds.refundable.excess", DUE_2,
                new BigDecimal("1880.01"));
        assertTrue(exception.getDefaultUserMessage().contains("1880"), exception.getDefaultUserMessage());
        assertTrue(exception.getDefaultUserMessage().contains("3120"), exception.getDefaultUserMessage());

        service.validateRefundFromParkedExcess(loan, DUE_2, BigDecimal.valueOf(1880));
    }

    @Test
    void refundOfParkedExcessMustBeMoreThanZeroInTheLoanCurrency() {
        businessDate(BEFORE_DUE_1);
        pool.set(BigDecimal.valueOf(5000));

        assertRefundRefused("error.msg.loan.refund.exceeds.refundable.excess", BEFORE_DUE_1, BigDecimal.ZERO);
        // Rounds to 0.00 in a two-decimal currency.
        assertRefundRefused("error.msg.loan.refund.exceeds.refundable.excess", BEFORE_DUE_1, new BigDecimal("0.004"));
    }

    @Test
    void refundOfEverythingParkedIsAcceptedWhenNothingIsDueOrOverdue() {
        businessDate(BEFORE_DUE_1);
        pool.set(BigDecimal.valueOf(5000));

        service.validateRefundFromParkedExcess(loan, BEFORE_DUE_1, BigDecimal.valueOf(5000));

        assertRefundRefused("error.msg.loan.refund.exceeds.refundable.excess", BEFORE_DUE_1, new BigDecimal("5000.01"));
    }

    @Test
    void aRefundOfParkedExcessIsStampedWithItsAmountAndSubType() throws ReflectiveOperationException {
        final LoanRefundService loanRefundService = mockCollaboratorsForARefund();
        businessDate(BEFORE_DUE_1);
        pool.set(BigDecimal.valueOf(5000));

        service.makeRefundFromParkedExcess(1L, new CommandProcessingResultBuilder(), BEFORE_DUE_1, BigDecimal.valueOf(2000), null, null,
                ExternalId.empty());

        final ArgumentCaptor<LoanTransaction> posted = ArgumentCaptor.forClass(LoanTransaction.class);
        verify(loanRefundService).makeRefundForActiveLoan(eq(loan), posted.capture());
        final LoanTransaction refund = posted.getValue();
        assertTrue(refund.isRefundFromParkedExcess());
        assertEquals(0, BigDecimal.valueOf(2000).compareTo(refund.getExcessPayment(CURRENCY).getAmount()));
        assertEquals("EXCESS_REFUND", TransactionMetaData.deserialize(refund.getTransactionMetaData()).getTransactionSubType());
    }

    @Test
    void aRefundThatIsNotPaidOutOfTheParkedExcessCarriesNoStamp() throws ReflectiveOperationException {
        final LoanRefundService loanRefundService = mockCollaboratorsForARefund();
        businessDate(BEFORE_DUE_1);

        service.makeRefundForActiveLoan(1L, new CommandProcessingResultBuilder(), BEFORE_DUE_1, BigDecimal.valueOf(2000), null, null,
                ExternalId.empty());

        final ArgumentCaptor<LoanTransaction> posted = ArgumentCaptor.forClass(LoanTransaction.class);
        verify(loanRefundService).makeRefundForActiveLoan(eq(loan), posted.capture());
        assertFalse(posted.getValue().isRefundFromParkedExcess());
        assertNull(posted.getValue().getTransactionMetaData());
    }

    @Test
    void aRefusedRefundOfParkedExcessPostsNothing() throws ReflectiveOperationException {
        final LoanRefundService loanRefundService = mockCollaboratorsForARefund();
        businessDate(BEFORE_DUE_1);
        pool.set(BigDecimal.valueOf(5000));

        assertThrows(GeneralPlatformDomainRuleException.class, () -> service.makeRefundFromParkedExcess(1L,
                new CommandProcessingResultBuilder(), BEFORE_DUE_1, new BigDecimal("5000.01"), null, null, ExternalId.empty()));

        verify(loanRefundService, never()).makeRefundForActiveLoan(any(), any());
    }

    /**
     * Posting a refund runs through validators, repositories and event services that play no part in what is asserted
     * here: every collaborator the set-up left empty becomes a mock. Returns the one that receives the refund.
     */
    private LoanRefundService mockCollaboratorsForARefund() throws ReflectiveOperationException {
        for (final Field field : LoanAccountDomainServiceJpa.class.getDeclaredFields()) {
            field.setAccessible(true);
            if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive() && field.get(service) == null) {
                field.set(service, Mockito.mock(field.getType()));
            }
        }
        // The delinquency tag is re-derived after every refund; it reads services that are not under test here.
        lenient().doNothing().when(service).setLoanDelinquencyTag(any(), any());
        final Field assembler = LoanAccountDomainServiceJpa.class.getDeclaredField("loanAccountAssembler");
        assembler.setAccessible(true);
        lenient().when(((LoanAssembler) assembler.get(service)).assembleFrom(1L)).thenReturn(loan);
        final Field refundService = LoanAccountDomainServiceJpa.class.getDeclaredField("loanRefundService");
        refundService.setAccessible(true);
        return (LoanRefundService) refundService.get(service);
    }

    private GeneralPlatformDomainRuleException assertRefundRefused(final String code, final LocalDate date, final BigDecimal amount) {
        final GeneralPlatformDomainRuleException exception = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> service.validateRefundFromParkedExcess(loan, date, amount));
        assertEquals(code, exception.getGlobalisationMessageCode());
        return exception;
    }

    private static void businessDate(final LocalDate date) {
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, date)));
    }

    private void verifySweep(final org.mockito.verification.VerificationMode mode, final LocalDate date, final BigDecimal amount) {
        verify(service, mode).makeRepayment(eq(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT), eq(loan), eq(date),
                argThat(value -> value != null && value.compareTo(amount) == 0), any(), any(), any(), anyBoolean(), any(), anyBoolean(),
                any(), any(), anyBoolean());
    }

    private void verifySweepCount(final int count) {
        verify(service, times(count)).makeRepayment(any(), any(), any(), any(), any(), any(), any(), anyBoolean(), any(), anyBoolean(),
                any(), any(), anyBoolean());
    }

    /**
     * Installment 1 as a refund leaves it: the sweep posted on its due date paid 1,000 of the 3,120 due (the interest
     * and 880 of the principal), and is the loan's latest transaction.
     */
    private void installmentOneSweptShortOnItsDueDate() {
        final LoanRepaymentScheduleInstallment first = installments.get(0);
        first.payInterestComponent(DUE_1, first.getInterestOutstanding(CURRENCY));
        first.payPrincipalComponent(DUE_1, Money.of(CURRENCY, BigDecimal.valueOf(880)));
        first.updateObligationsMet(CURRENCY, DUE_1);
        final LoanTransaction sweep = transactionDated(DUE_1);
        lenient().when(sweep.isRepaymentFromExcessAmount()).thenReturn(true);
        lenient().when(sweep.isNotReversed()).thenReturn(true);
        lenient().when(loan.getLoanTransactions()).thenReturn(List.of(sweep));
        lenient().when(loan.getLastUserTransactionDate()).thenReturn(DUE_1);
    }

    private void activePenaltyDated(final LocalDate date) {
        final LoanCharge penalty = Mockito.mock(LoanCharge.class);
        lenient().when(penalty.isActive()).thenReturn(true);
        lenient().when(penalty.isOverdueInstallmentCharge()).thenReturn(true);
        lenient().when(penalty.getDueLocalDate()).thenReturn(date);
        lenient().when(loan.getLoanCharges()).thenReturn(Set.of(penalty));
    }

    private void payOffSchedule() {
        for (final LoanRepaymentScheduleInstallment installment : installments) {
            installment.payInterestComponent(installment.getDueDate(), installment.getInterestOutstanding(CURRENCY));
            installment.payPrincipalComponent(installment.getDueDate(), installment.getPrincipalOutstanding(CURRENCY));
            installment.updateObligationsMet(CURRENCY, installment.getDueDate());
        }
    }

    private static LoanTransaction transactionDated(final LocalDate date) {
        final LoanTransaction transaction = Mockito.mock(LoanTransaction.class);
        lenient().when(transaction.getTransactionDate()).thenReturn(date);
        return transaction;
    }

    private static LoanTransaction repaymentDated(final LocalDate date) {
        final LoanTransaction transaction = transactionDated(date);
        lenient().when(transaction.isRepayment()).thenReturn(true);
        return transaction;
    }

    private static Money smaller(final Money first, final Money second) {
        return first.isGreaterThan(second) ? second : first;
    }

    private LoanRepaymentScheduleInstallment installment(final int number, final LocalDate from, final LocalDate due) {
        return new LoanRepaymentScheduleInstallment(loan, number, from, due, BigDecimal.valueOf(3000), BigDecimal.valueOf(120),
                BigDecimal.ZERO, BigDecimal.ZERO, false, null, BigDecimal.ZERO);
    }

    private void setField(final String name, final Object value) throws ReflectiveOperationException {
        final Field field = LoanAccountDomainServiceJpa.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }
}
