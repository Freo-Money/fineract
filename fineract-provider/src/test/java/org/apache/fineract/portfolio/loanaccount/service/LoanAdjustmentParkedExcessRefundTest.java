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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanLifecycleStateMachine;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallmentRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidLoanTransactionTypeException;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleType;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanChargeValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanTransactionValidator;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentParameter;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentServiceImpl;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Reversals around a refund paid out of the parked excess. Undoing the refund only returns money to the parked excess,
 * so the guard that protects parked money already used does not stop it, whatever is parked now; it is refused only
 * where the nightly job would never move the returned money on. The due dates that passed while the money was out are
 * settled from it at once, each on its date. A repayment whose parked money has since been refunded cannot be reversed
 * before that refund.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoanAdjustmentParkedExcessRefundTest {

    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("INR", 2, 1);
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = Mockito.mockStatic(MoneyHelper.class);
    private static final LocalDate REFUND_DATE = LocalDate.of(2027, 1, 20);
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2027, 2, 8);

    @Mock
    private LoanTransactionValidator loanTransactionValidator;
    @Mock
    private LoanChargeValidator loanChargeValidator;
    @Mock
    private ReprocessLoanTransactionsService reprocessLoanTransactionsService;
    @Mock
    private BusinessEventNotifierService businessEventNotifierService;
    @Mock
    private LoanJournalEntryPoster journalEntryPoster;
    @Mock
    private LoanDownPaymentHandlerService loanDownPaymentHandlerService;
    @Mock
    private LoanAccountDomainService loanAccountDomainService;
    @Mock
    private LoanRepositoryWrapper loanRepositoryWrapper;
    @Mock
    private LoanRepaymentScheduleInstallmentRepository loanRepaymentScheduleInstallmentRepository;
    @Mock
    private LoanUtilService loanUtilService;
    @Mock
    private LoanLifecycleStateMachine loanLifecycleStateMachine;
    @Mock
    private LoanAccrualsProcessingService loanAccrualsProcessingService;
    @Mock
    private AccountTransfersWritePlatformService accountTransfersWritePlatformService;

    @InjectMocks
    private LoanAdjustmentServiceImpl underTest;

    private Loan loan;
    private LoanTransaction newTransactionDetail;
    private final ExternalId reversalExternalId = ExternalId.generate();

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
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        ThreadLocalContextUtil.setActionContext(ActionContext.DEFAULT);
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, BUSINESS_DATE)));
        loan = mock(Loan.class);
        final LoanProductRelatedDetail detail = mock(LoanProductRelatedDetail.class);
        when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        when(detail.getLoanScheduleType()).thenReturn(LoanScheduleType.CUMULATIVE);
        when(loan.getLoanProductRelatedDetail()).thenReturn(detail);
        when(loan.getLoanRepaymentScheduleDetail()).thenReturn(detail);
        when(loan.getCurrency()).thenReturn(CURRENCY);
        when(loan.getStatus()).thenReturn(LoanStatus.ACTIVE);
        newTransactionDetail = mock(LoanTransaction.class);
        // What the whole undo needs beyond the reversal itself.
        final ScheduleGeneratorDTO scheduleGeneratorDTO = mock(ScheduleGeneratorDTO.class);
        when(scheduleGeneratorDTO.getHolidayDetailDTO()).thenReturn(mock(HolidayDetailDTO.class));
        when(loanUtilService.buildScheduleGeneratorDTO(any(), any())).thenReturn(scheduleGeneratorDTO);
        when(loanRepositoryWrapper.saveAndFlush(loan)).thenReturn(loan);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void aRefundOfParkedExcessCanBeUndoneWhenNothingIsParkedAnyMore() {
        // Everything parked was refunded, so the pool is empty: the guard must not read the refund's portion as
        // parked money that has been used.
        when(loan.getTotalExcessPaymentAmount()).thenReturn(null);
        final LoanTransaction refund = refundOfParkedExcess(5000);

        underTest.adjustExistingTransaction(loan, newTransactionDetail, refund, null, reversalExternalId);

        verify(refund).reverse(reversalExternalId);
        verify(reprocessLoanTransactionsService).reprocessTransactions(loan);
    }

    @Test
    void aRefundOfParkedExcessCanBeUndoneOnAPaidOffOrOverpaidLoan() {
        when(loan.getStatus()).thenReturn(LoanStatus.OVERPAID);
        final LoanTransaction onOverpaid = refundOfParkedExcess(5000);
        underTest.adjustExistingTransaction(loan, newTransactionDetail, onOverpaid, null, reversalExternalId);
        verify(onOverpaid).reverse(reversalExternalId);

        when(loan.getStatus()).thenReturn(LoanStatus.CLOSED_OBLIGATIONS_MET);
        when(loan.isClosedObligationsMet()).thenReturn(true);
        final LoanTransaction onClosed = refundOfParkedExcess(5000);
        underTest.adjustExistingTransaction(loan, newTransactionDetail, onClosed, null, reversalExternalId);
        verify(onClosed).reverse(reversalExternalId);
    }

    @Test
    void aRefundOfParkedExcessCannotBeUndoneOnALoanClosedAsRescheduled() {
        // The nightly job never looks at such a loan, so the returned money would stay parked for good.
        when(loan.getStatus()).thenReturn(LoanStatus.CLOSED_RESCHEDULE_OUTSTANDING_AMOUNT);
        final LoanTransaction refund = refundOfParkedExcess(5000);

        final InvalidLoanTransactionTypeException exception = assertThrows(InvalidLoanTransactionTypeException.class,
                () -> underTest.adjustExistingTransaction(loan, newTransactionDetail, refund, null, reversalExternalId));

        assertEquals("error.msg.loan.transaction.excess.refund.undo.not.allowed.in.loan.status", exception.getGlobalisationMessageCode());
        verify(refund, never()).reverse(any(ExternalId.class));
        verify(reprocessLoanTransactionsService, never()).reprocessTransactions(any());
    }

    @Test
    void undoingARefundOfParkedExcessSettlesTheDueDatesThatPassedSinceTheRefund() {
        final LoanTransaction refund = refundOfParkedExcess(4000);

        undo(refund);

        // After the replay has put the money back and the status is derived, before delinquency is worked out. Which
        // due dates are settled, and when they are left to the nightly job, is the domain service's own rule.
        final InOrder order = inOrder(reprocessLoanTransactionsService, loanLifecycleStateMachine, loanAccountDomainService);
        order.verify(reprocessLoanTransactionsService).reprocessTransactions(loan);
        order.verify(loanLifecycleStateMachine).determineAndTransition(any(), any());
        order.verify(loanAccountDomainService).settleParkedExcessDueDatesAfterRefundUndo(loan, REFUND_DATE);
        order.verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
        // Not the settlement that follows a back-dated repayment: that one reconciles penalties for every due date.
        verify(loanAccountDomainService, never()).settleParkedExcessForDueDatesFrom(any(), any(), anyBoolean());
    }

    @Test
    void undoingARefundThatDidNotComeOutOfTheParkedExcessSettlesNothing() {
        // A refund of the older kind, which un-pays installments: it carries no parked portion.
        final LoanTransaction refund = refundOfParkedExcess(4000);
        when(refund.isRefundFromParkedExcess()).thenReturn(false);
        final Money noParkedPortion = Money.zero(CURRENCY);
        when(refund.getExcessPayment(CURRENCY)).thenReturn(noParkedPortion);

        undo(refund);

        verify(reprocessLoanTransactionsService).reprocessTransactions(loan);
        verify(loanAccountDomainService, never()).settleParkedExcessDueDatesAfterRefundUndo(any(), any());
        verify(loanAccountDomainService, never()).settleParkedExcessForDueDatesFrom(any(), any(), anyBoolean());
    }

    @Test
    void aRepaymentWhoseParkedMoneyWasRefundedCannotBeReversedBeforeTheRefund() {
        // The repayment parked 5,000; 3,000 of it has been refunded, so 2,000 is parked now.
        when(loan.getTotalExcessPaymentAmount()).thenReturn(BigDecimal.valueOf(2000));
        final LoanTransaction repayment = mock(LoanTransaction.class);
        when(repayment.getTypeOf()).thenReturn(LoanTransactionType.REPAYMENT);
        when(repayment.getTransactionDate()).thenReturn(LocalDate.of(2027, 1, 10));
        final Money parkedByRepayment = Money.of(CURRENCY, BigDecimal.valueOf(5000));
        when(repayment.getExcessPayment(CURRENCY)).thenReturn(parkedByRepayment);

        final InvalidLoanTransactionTypeException exception = assertThrows(InvalidLoanTransactionTypeException.class,
                () -> underTest.adjustExistingTransaction(loan, newTransactionDetail, repayment, null, reversalExternalId));

        assertEquals("error.msg.loan.transaction.parked.excess.already.consumed", exception.getGlobalisationMessageCode());
        assertTrue(exception.getDefaultUserMessage().contains("refund"), exception.getDefaultUserMessage());
        verify(repayment, never()).reverse(any(ExternalId.class));
    }

    private void undo(final LoanTransaction transaction) {
        final LoanAdjustmentParameter undo = LoanAdjustmentParameter.builder().transactionAmount(BigDecimal.ZERO)
                .transactionDate(BUSINESS_DATE).txnExternalId(ExternalId.empty()).reversalTxnExternalId(reversalExternalId).build();
        underTest.adjustLoanTransaction(loan, transaction, undo, 1L, new HashMap<>());
        verify(transaction).reverse(reversalExternalId);
    }

    private static LoanTransaction refundOfParkedExcess(final long amount) {
        final LoanTransaction refund = mock(LoanTransaction.class);
        when(refund.getTypeOf()).thenReturn(LoanTransactionType.REFUND_FOR_ACTIVE_LOAN);
        when(refund.isRefundForActiveLoan()).thenReturn(true);
        when(refund.isRefundFromParkedExcess()).thenReturn(true);
        when(refund.getTransactionDate()).thenReturn(REFUND_DATE);
        final Money refunded = Money.of(CURRENCY, BigDecimal.valueOf(amount));
        when(refund.getExcessPayment(CURRENCY)).thenReturn(refunded);
        return refund;
    }
}
