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

import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.List;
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
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidBy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanLifecycleStateMachine;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallmentRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionToRepaymentScheduleMapping;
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
 * Undoing a waiver with the transaction undo (the call operations use for every reversal). On a parking loan what is
 * due again, a charge or waived interest, is settled from the parked excess on the due date of its installment, once
 * the loan has been replayed and its status derived, and before delinquency is worked out. An undone repayment settles
 * nothing, and neither does a loan without parking.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoanAdjustmentUndoWaiveWithParkedExcessTest {

    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("INR", 2, 1);
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = Mockito.mockStatic(MoneyHelper.class);
    private static final LocalDate CHARGE_DUE = LocalDate.of(2027, 2, 1);
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2027, 2, 15);

    @Mock
    private LoanTransactionValidator loanTransactionValidator;
    @Mock
    private LoanRepositoryWrapper loanRepositoryWrapper;
    @Mock
    private LoanAccountDomainService loanAccountDomainService;
    @Mock
    private AccountTransfersWritePlatformService accountTransfersWritePlatformService;
    @Mock
    private BusinessEventNotifierService businessEventNotifierService;
    @Mock
    private LoanUtilService loanUtilService;
    @Mock
    private LoanRepaymentScheduleInstallmentRepository loanRepaymentScheduleInstallmentRepository;
    @Mock
    private LoanLifecycleStateMachine loanLifecycleStateMachine;
    @Mock
    private LoanDownPaymentHandlerService loanDownPaymentHandlerService;
    @Mock
    private LoanAccrualsProcessingService loanAccrualsProcessingService;
    @Mock
    private LoanChargeValidator loanChargeValidator;
    @Mock
    private LoanJournalEntryPoster journalEntryPoster;

    @InjectMocks
    private LoanAdjustmentServiceImpl underTest;

    private Loan loan;
    private LoanProductRelatedDetail detail;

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
        detail = mock(LoanProductRelatedDetail.class);
        when(detail.getLoanScheduleType()).thenReturn(LoanScheduleType.CUMULATIVE);
        when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        when(loan.getLoanProductRelatedDetail()).thenReturn(detail);
        when(loan.getLoanRepaymentScheduleDetail()).thenReturn(detail);
        when(loan.getCurrency()).thenReturn(CURRENCY);
        when(loan.getStatus()).thenReturn(LoanStatus.ACTIVE);
        final ScheduleGeneratorDTO scheduleGeneratorDTO = mock(ScheduleGeneratorDTO.class);
        final HolidayDetailDTO holidayDetailDTO = mock(HolidayDetailDTO.class);
        when(scheduleGeneratorDTO.getHolidayDetailDTO()).thenReturn(holidayDetailDTO);
        when(loanUtilService.buildScheduleGeneratorDTO(any(), any())).thenReturn(scheduleGeneratorDTO);
        when(loanRepositoryWrapper.saveAndFlush(loan)).thenReturn(loan);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void undoingAWaiverOnAParkingLoanSettlesTheChargeOnItsDueDateAfterTheReplay() {
        final LoanTransaction waiver = waiverOfChargesDue(CHARGE_DUE);

        undo(waiver);

        final InOrder order = inOrder(loanDownPaymentHandlerService, loanLifecycleStateMachine, loanAccountDomainService);
        order.verify(loanDownPaymentHandlerService).handleRepaymentOrRecoveryOrWaiverTransaction(any(), any(), any(), any());
        order.verify(loanLifecycleStateMachine).determineAndTransition(any(), any());
        order.verify(loanAccountDomainService).settleParkedExcessForDueDatesFrom(loan, CHARGE_DUE, false);
        order.verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    @Test
    void theEarliestDueDateIsUsedWhenAWaiverCoversSeveralCharges() {
        undo(waiverOfChargesDue(CHARGE_DUE.plusMonths(1), null, CHARGE_DUE));

        verify(loanAccountDomainService).settleParkedExcessForDueDatesFrom(loan, CHARGE_DUE, false);
    }

    @Test
    void undoingAWaiverOnALoanWithoutParkingSettlesNothing() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);

        undo(waiverOfChargesDue(CHARGE_DUE));

        verify(loanAccountDomainService, never()).settleParkedExcessForDueDatesFrom(any(), any(), anyBoolean());
        verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    @Test
    void undoingAnInterestWaiverOnAParkingLoanSettlesItsInstallmentOnTheDueDateAfterTheReplay() {
        final LoanTransaction waiver = waiverOfInterestDue(CHARGE_DUE.plusMonths(1), CHARGE_DUE);
        assertFalse(waiver.getLoanTransactionToRepaymentScheduleMappings().isEmpty());

        undo(waiver);

        // The reversal dropped the waiver's links to its installments: the due date had to be read before it.
        assertTrue(waiver.getLoanTransactionToRepaymentScheduleMappings().isEmpty());
        final InOrder order = inOrder(loanDownPaymentHandlerService, loanLifecycleStateMachine, loanAccountDomainService);
        order.verify(loanDownPaymentHandlerService).handleRepaymentOrRecoveryOrWaiverTransaction(any(), any(), any(), any());
        order.verify(loanLifecycleStateMachine).determineAndTransition(any(), any());
        order.verify(loanAccountDomainService).settleParkedExcessForDueDatesFrom(loan, CHARGE_DUE, false);
        order.verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    @Test
    void undoingAnInterestWaiverThatCoveredNoInstallmentSettlesNothing() {
        undo(waiverOfInterestDue());

        verify(loanAccountDomainService, never()).settleParkedExcessForDueDatesFrom(any(), any(), anyBoolean());
        verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    @Test
    void undoingAnInterestWaiverOnALoanWithoutParkingSettlesNothing() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);

        undo(waiverOfInterestDue(CHARGE_DUE));

        verify(loanAccountDomainService, never()).settleParkedExcessForDueDatesFrom(any(), any(), anyBoolean());
        verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    @Test
    void undoingARepaymentOnAParkingLoanSettlesNothing() {
        final LoanTransaction repayment = LoanTransaction.repayment(null, Money.of(CURRENCY, BigDecimal.valueOf(3120)), null,
                LocalDate.of(2027, 1, 25), ExternalId.empty());

        undo(repayment);

        verify(loanAccountDomainService, never()).settleParkedExcessForDueDatesFrom(any(), any(), anyBoolean());
        verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    private void undo(final LoanTransaction transaction) {
        final LoanAdjustmentParameter undo = LoanAdjustmentParameter.builder().transactionAmount(BigDecimal.ZERO)
                .transactionDate(BUSINESS_DATE).txnExternalId(ExternalId.empty()).reversalTxnExternalId(ExternalId.empty()).build();
        underTest.adjustLoanTransaction(loan, transaction, undo, 1L, new HashMap<>());
        assertTrue(transaction.isReversed());
    }

    // Real transactions: several of their type checks stop holding once the undo has reversed them.
    private LoanTransaction waiverOfChargesDue(final LocalDate... dueDates) {
        final Money waived = Money.of(CURRENCY, BigDecimal.valueOf(200));
        final Money zero = Money.zero(CURRENCY);
        final LoanTransaction waiver = LoanTransaction.waiveLoanCharge(loan, null, waived, LocalDate.of(2027, 1, 25), waived, zero, zero,
                ExternalId.empty());
        for (final LocalDate dueDate : dueDates) {
            final LoanCharge charge = mock(LoanCharge.class);
            when(charge.getLoan()).thenReturn(loan);
            when(charge.getEffectiveDueDate()).thenReturn(dueDate);
            final LoanChargePaidBy paidBy = mock(LoanChargePaidBy.class);
            when(paidBy.getLoanCharge()).thenReturn(charge);
            waiver.getLoanChargesPaid().add(paidBy);
        }
        when(loan.getLoanTransactions()).thenReturn(List.of(waiver));
        return waiver;
    }

    private LoanTransaction waiverOfInterestDue(final LocalDate... dueDates) {
        final Money waived = Money.of(CURRENCY, BigDecimal.valueOf(300));
        final LoanTransaction waiver = LoanTransaction.waiver(null, loan, waived, LocalDate.of(2027, 1, 25), waived, Money.zero(CURRENCY),
                ExternalId.empty());
        for (final LocalDate dueDate : dueDates) {
            final LoanRepaymentScheduleInstallment installment = mock(LoanRepaymentScheduleInstallment.class);
            when(installment.getDueDate()).thenReturn(dueDate);
            final LoanTransactionToRepaymentScheduleMapping mapping = mock(LoanTransactionToRepaymentScheduleMapping.class);
            when(mapping.getLoanRepaymentScheduleInstallment()).thenReturn(installment);
            waiver.getLoanTransactionToRepaymentScheduleMappings().add(mapping);
        }
        when(loan.getLoanTransactions()).thenReturn(List.of(waiver));
        return waiver;
    }
}
