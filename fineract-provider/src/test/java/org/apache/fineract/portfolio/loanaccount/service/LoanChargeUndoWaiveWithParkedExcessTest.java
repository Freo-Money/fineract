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

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidBy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanChargeValidator;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Undoing a charge waiver makes the charge due again. With excess payment parking that changes how earlier payments
 * split between installments and the parked excess, so the loan is replayed at once: an undo that would leave a later
 * sweep or refund of parked excess without funds is refused at the undo, not by whatever replays the loan next. The
 * charge is then settled from the parked excess if its installment is already due. A loan without parking is neither
 * replayed nor settled, as before.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoanChargeUndoWaiveWithParkedExcessTest {

    private static final Long LOAN_ID = 1L;
    private static final Long TRANSACTION_ID = 10L;
    private static final LocalDate CHARGE_DUE = LocalDate.of(2027, 2, 1);
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2027, 2, 15);

    @Mock
    private LoanTransactionRepository loanTransactionRepository;
    @Mock
    private LoanAssembler loanAssembler;
    @Mock
    private BusinessEventNotifierService businessEventNotifierService;
    @Mock
    private LoanChargeValidator loanChargeValidator;
    @Mock
    private LoanJournalEntryPoster loanJournalEntryPoster;
    @Mock
    private ReprocessLoanTransactionsService reprocessLoanTransactionsService;
    @Mock
    private LoanAccountDomainService loanAccountDomainService;

    @InjectMocks
    private LoanChargeWritePlatformServiceImpl loanChargeWritePlatformService;

    private JsonCommand command;
    private Loan loan;
    private LoanProductRelatedDetail detail;
    private LoanTransaction waiver;

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        ThreadLocalContextUtil.setActionContext(ActionContext.DEFAULT);
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, BUSINESS_DATE)));
        command = mock(JsonCommand.class);
        when(command.entityId()).thenReturn(TRANSACTION_ID);
        when(command.getLoanId()).thenReturn(LOAN_ID);

        final MonetaryCurrency currency = mock(MonetaryCurrency.class);
        loan = mock(Loan.class);
        detail = mock(LoanProductRelatedDetail.class);
        when(loan.getId()).thenReturn(LOAN_ID);
        when(loan.getStatus()).thenReturn(LoanStatus.ACTIVE);
        when(loan.getCurrency()).thenReturn(currency);
        when(loan.getLoanProductRelatedDetail()).thenReturn(detail);
        when(loanAssembler.assembleFrom(LOAN_ID)).thenReturn(loan);

        final Money waived = mock(Money.class);
        when(waived.getAmount()).thenReturn(BigDecimal.valueOf(200));
        final LoanCharge loanCharge = mock(LoanCharge.class);
        when(loanCharge.getChargeTimeType()).thenReturn(ChargeTimeType.SPECIFIED_DUE_DATE);
        when(loanCharge.isWaived()).thenReturn(true);
        when(loanCharge.getAmountWaived(currency)).thenReturn(waived);
        when(loanCharge.amountOutstanding()).thenReturn(BigDecimal.ZERO);
        when(loanCharge.getDueDate()).thenReturn(CHARGE_DUE);
        when(loanCharge.getEffectiveDueDate()).thenReturn(CHARGE_DUE);
        when(loanCharge.getLoan()).thenReturn(loan);

        final LoanRepaymentScheduleInstallment installment = mock(LoanRepaymentScheduleInstallment.class);
        when(installment.getFromDate()).thenReturn(LocalDate.of(2027, 1, 1));
        when(installment.getDueDate()).thenReturn(CHARGE_DUE);
        when(installment.getFeeChargesWaived(currency)).thenReturn(waived);
        when(loan.getRepaymentScheduleInstallments()).thenReturn(List.of(installment));

        final LoanChargePaidBy paidBy = mock(LoanChargePaidBy.class);
        when(paidBy.getLoanCharge()).thenReturn(loanCharge);
        waiver = mock(LoanTransaction.class);
        when(waiver.getTypeOf()).thenReturn(LoanTransactionType.WAIVE_CHARGES);
        when(waiver.isNotReversed()).thenReturn(true);
        when(waiver.getLoanChargesPaid()).thenReturn(Set.of(paidBy));
        when(waiver.getLoan()).thenReturn(loan);
        when(waiver.getTransactionDate()).thenReturn(LocalDate.of(2027, 1, 25));
        when(loanTransactionRepository.findByIdAndLoanId(TRANSACTION_ID, LOAN_ID)).thenReturn(Optional.of(waiver));
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void undoingAWaiverOnAParkingLoanReplaysTheLoanThenSettlesTheCharge() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(true);

        loanChargeWritePlatformService.undoWaiveLoanCharge(command);

        verify(waiver).reverse();
        final InOrder order = inOrder(reprocessLoanTransactionsService, loanAccountDomainService);
        order.verify(reprocessLoanTransactionsService).reprocessTransactions(loan);
        order.verify(loanAccountDomainService).settleParkedExcessForDueDatesFrom(loan, CHARGE_DUE, false);
        order.verify(loanAccountDomainService).setLoanDelinquencyTag(loan, BUSINESS_DATE);
    }

    @Test
    void undoingAWaiverOnALoanWithoutParkingDoesNotReplayIt() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);

        loanChargeWritePlatformService.undoWaiveLoanCharge(command);

        verify(waiver).reverse();
        verify(reprocessLoanTransactionsService, never()).reprocessTransactions(loan);
        verify(loanAccountDomainService, never()).settleParkedExcessForDueDatesFrom(any(), any(), anyBoolean());
        verify(loanAccountDomainService, never()).setLoanDelinquencyTag(any(), any());
    }

    @Test
    void anUndoThatWouldLeaveParkedExcessShortIsRefusedAtTheUndo() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        final GeneralPlatformDomainRuleException unfunded = new GeneralPlatformDomainRuleException(
                LoanChargeWritePlatformServiceImpl.UNFUNDED_EXCESS_REFUND_ON_REPLAY, "refund of 3000 exceeds the parked excess of 2800");
        doThrow(unfunded).when(reprocessLoanTransactionsService).reprocessTransactions(loan);

        // The refusal surfaces to the caller, so the whole undo rolls back with its transaction.
        assertSame(unfunded,
                assertThrows(GeneralPlatformDomainRuleException.class, () -> loanChargeWritePlatformService.undoWaiveLoanCharge(command)));
        verify(loanAccountDomainService, never()).settleParkedExcessForDueDatesFrom(any(), any(), anyBoolean());
    }
}
