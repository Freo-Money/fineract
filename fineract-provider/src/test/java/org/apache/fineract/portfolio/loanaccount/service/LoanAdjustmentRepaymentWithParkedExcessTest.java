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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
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
import org.apache.fineract.portfolio.loanaccount.domain.LoanEvent;
import org.apache.fineract.portfolio.loanaccount.domain.LoanLifecycleStateMachine;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallmentRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidLoanStateTransitionException;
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
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Adjusting a repayment to another date or amount on a parking loan. The replacement is a new repayment, so once the
 * loan has been replayed and its status derived it gets the same parking steps as a repayment that is posted (due dates
 * it now covers swept on their dates, payoff reclassification), before delinquency is worked out. A plain undo creates
 * no replacement and a loan without parking has nothing parked, so neither settles anything.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoanAdjustmentRepaymentWithParkedExcessTest {

    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("INR", 2, 1);
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = Mockito.mockStatic(MoneyHelper.class);
    private static final LocalDate POSTED_ON = LocalDate.of(2027, 2, 20);
    private static final LocalDate ADJUSTED_TO = LocalDate.of(2027, 1, 1);
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2027, 2, 25);

    @Mock
    private LoanTransactionValidator loanTransactionValidator;
    @Mock
    private LoanTransactionRepository loanTransactionRepository;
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
    private HolidayDetailDTO holidayDetailDTO;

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
        holidayDetailDTO = mock(HolidayDetailDTO.class);
        when(scheduleGeneratorDTO.getHolidayDetailDTO()).thenReturn(holidayDetailDTO);
        when(loanUtilService.buildScheduleGeneratorDTO(any(), any())).thenReturn(scheduleGeneratorDTO);
        when(loanRepositoryWrapper.saveAndFlush(loan)).thenReturn(loan);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void adjustingARepaymentOnAParkingLoanSettlesForItsReplacementAfterTheReplay() {
        final LoanTransaction repayment = repayment();

        adjust(repayment, ADJUSTED_TO, BigDecimal.valueOf(1000));

        final ArgumentCaptor<LoanTransaction> replacement = ArgumentCaptor.forClass(LoanTransaction.class);
        final InOrder order = inOrder(loanDownPaymentHandlerService, loanTransactionRepository, loanLifecycleStateMachine,
                loanAccountDomainService);
        order.verify(loanDownPaymentHandlerService).handleRepaymentOrRecoveryOrWaiverTransaction(any(), any(), any(), any());
        order.verify(loanTransactionRepository).saveAndFlush(any(LoanTransaction.class));
        order.verify(loanLifecycleStateMachine).determineAndTransition(any(), any());
        order.verify(loanAccountDomainService).settleParkedExcessAfterRepayment(same(loan), replacement.capture(), same(holidayDetailDTO));
        order.verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
        assertTrue(repayment.isReversed());
        assertFalse(replacement.getValue().isReversed());
        assertTrue(replacement.getValue().isRepayment());
        assertEquals(ADJUSTED_TO, replacement.getValue().getTransactionDate());
        assertEquals(0, BigDecimal.valueOf(1000).compareTo(replacement.getValue().getAmount()));
    }

    @Test
    void undoingARepaymentOnAParkingLoanSettlesNothing() {
        final LoanTransaction repayment = repayment();

        adjust(repayment, BUSINESS_DATE, BigDecimal.ZERO);

        assertTrue(repayment.isReversed());
        verify(loanAccountDomainService, never()).settleParkedExcessAfterRepayment(any(), any(), any());
        verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    @Test
    void adjustingARepaymentOnALoanWithoutParkingSettlesNothing() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);

        adjust(repayment(), ADJUSTED_TO, BigDecimal.valueOf(1000));

        verify(loanAccountDomainService, never()).settleParkedExcessAfterRepayment(any(), any(), any());
        verify(loanAccountDomainService).setLoanDelinquencyTag(eq(loan), eq(BUSINESS_DATE));
    }

    @Test
    void aReplacementDatedBeforeTheClientTransferDateIsSavedButNothingIsSwept() {
        // The adjustment itself is only checked against the date of the transaction it replaces; a sweep dated after
        // the replacement could still be before the transfer date and would be refused, taking the adjustment with it.
        doThrow(new InvalidLoanStateTransitionException("repayment.or.waiver", "cannot.be.made.before.client.transfer.date", "refused"))
                .when(loanTransactionValidator)
                .validateActivityNotBeforeClientOrGroupTransferDate(any(), eq(LoanEvent.LOAN_REPAYMENT_OR_WAIVER), eq(ADJUSTED_TO));
        final LoanTransaction repayment = repayment();

        adjust(repayment, ADJUSTED_TO, BigDecimal.valueOf(1000));

        assertTrue(repayment.isReversed());
        verify(loanTransactionRepository).saveAndFlush(any(LoanTransaction.class));
        verify(loanAccountDomainService, never()).settleParkedExcessAfterRepayment(any(), any(), any());
        verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    @Test
    void aReplacementDatedBeforeTheLastTransactionOfAHoldGuaranteeLoanIsSavedButNothingIsSwept() {
        // First call: the existing check of the adjusted transaction's own date. Second call: the replacement's date.
        doNothing()
                .doThrow(new InvalidLoanStateTransitionException("repayment.or.waiver", "cannot.be.made.before.last.transaction.date",
                        "refused"))
                .when(loanTransactionValidator)
                .validateActivityNotBeforeLastTransactionDate(any(), any(), eq(LoanEvent.LOAN_REPAYMENT_OR_WAIVER));
        final LoanTransaction repayment = repayment();

        adjust(repayment, ADJUSTED_TO, BigDecimal.valueOf(1000));

        assertTrue(repayment.isReversed());
        verify(loanTransactionRepository).saveAndFlush(any(LoanTransaction.class));
        verify(loanAccountDomainService, never()).settleParkedExcessAfterRepayment(any(), any(), any());
        verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    private void adjust(final LoanTransaction transaction, final LocalDate date, final BigDecimal amount) {
        final LoanAdjustmentParameter parameter = LoanAdjustmentParameter.builder().transactionAmount(amount).transactionDate(date)
                .txnExternalId(ExternalId.empty()).reversalTxnExternalId(ExternalId.empty()).build();
        underTest.adjustLoanTransaction(loan, transaction, parameter, 1L, new HashMap<>());
    }

    // A real transaction: several of its type checks stop holding once the adjustment has reversed it.
    private static LoanTransaction repayment() {
        return LoanTransaction.repayment(null, Money.of(CURRENCY, BigDecimal.valueOf(1000)), null, POSTED_ON, ExternalId.empty());
    }
}
