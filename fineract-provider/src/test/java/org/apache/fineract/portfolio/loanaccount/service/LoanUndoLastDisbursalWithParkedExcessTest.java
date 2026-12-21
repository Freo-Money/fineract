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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.calls;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanDownPaymentTransactionValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanTransactionValidator;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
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
 * Undo of the last disbursal on a multi-tranche loan with parking. The undo reverses the repayments posted after that
 * disbursal but not a sweep of the parked excess, so it is refused while such a sweep is live; and the parked pool is
 * recomputed from the surviving transactions before the summary (whose overpayment is net of the pool) is refreshed.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoanUndoLastDisbursalWithParkedExcessTest {

    private static final Long LOAN_ID = 1L;
    private static final LocalDate DISBURSED_ON = LocalDate.of(2027, 2, 1);
    private static final String REACHED_THE_UNDO = "reached the undo";

    @Mock
    private LoanAssembler loanAssembler;
    @Mock
    private LoanTransactionValidator loanTransactionValidator;
    @Mock
    private LoanDownPaymentTransactionValidator loanDownPaymentTransactionValidator;
    @Mock
    private BusinessEventNotifierService businessEventNotifierService;
    @Mock
    private LoanUtilService loanUtilService;
    @Mock
    private LoanTransactionRepository loanTransactionRepository;
    @Mock
    private LoanBalanceService loanBalanceService;

    @InjectMocks
    private LoanWritePlatformServiceJpaRepositoryImpl loanWritePlatformService;

    private Loan loan;
    private LoanProductRelatedDetail detail;
    private LoanTransaction lastDisbursal;

    @BeforeEach
    void setUp() {
        loan = mock(Loan.class);
        detail = mock(LoanProductRelatedDetail.class);
        when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        when(loan.getLoanProductRelatedDetail()).thenReturn(detail);
        when(loan.isMultiDisburmentLoan()).thenReturn(true);
        final LoanDisbursementDetails firstTranche = mock(LoanDisbursementDetails.class);
        when(firstTranche.actualDisbursementDate()).thenReturn(DISBURSED_ON.minusMonths(1));
        final LoanDisbursementDetails secondTranche = mock(LoanDisbursementDetails.class);
        when(secondTranche.actualDisbursementDate()).thenReturn(DISBURSED_ON);
        when(loan.getDisbursementDetails()).thenReturn(List.of(firstTranche, secondTranche));
        when(loanAssembler.assembleFrom(LOAN_ID)).thenReturn(loan);

        final LoanTransaction firstDisbursal = transaction(2L, DISBURSED_ON.minusMonths(1));
        lastDisbursal = transaction(10L, DISBURSED_ON);
        when(loan.retrieveListOfTransactionsByType(LoanTransactionType.DISBURSEMENT))
                .thenReturn(new ArrayList<>(List.of(firstDisbursal, lastDisbursal)));
        // The undo itself is not under test: stop at its first step, which is only reached once every check has passed.
        doThrow(new IllegalStateException(REACHED_THE_UNDO)).when(loanBalanceService).updateLoanToLastDisbursalState(any(), any());
    }

    @Test
    void undoIsRefusedWhileASweepPostedAfterTheDisbursalIsLive() {
        transactionsOnLoan(lastDisbursal, sweep(12L, DISBURSED_ON, true));

        final GeneralPlatformDomainRuleException exception = assertThrows(GeneralPlatformDomainRuleException.class, this::undo);

        assertEquals("error.msg.loan.undo.last.disbursal.not.allowed.after.excess.sweep", exception.getGlobalisationMessageCode());
    }

    @Test
    void aSweepPostedBeforeTheDisbursalDoesNotBlockTheUndo() {
        // Same date, but posted first: none of the repayments the undo reverses can have funded it.
        transactionsOnLoan(sweep(8L, DISBURSED_ON, true), lastDisbursal);

        assertReachesTheUndo();
    }

    @Test
    void aSweepDatedBeforeTheDisbursalDoesNotBlockTheUndo() {
        // Posted later but dated earlier (after a back-dated repayment): the undo reverses nothing dated before the
        // disbursal, so the money it spent stays.
        transactionsOnLoan(lastDisbursal, sweep(12L, DISBURSED_ON.minusDays(3), true));

        assertReachesTheUndo();
    }

    @Test
    void aReversedSweepDoesNotBlockTheUndo() {
        transactionsOnLoan(lastDisbursal, sweep(12L, DISBURSED_ON, false));

        assertReachesTheUndo();
    }

    @Test
    void aLoanWithoutParkingIsNotChecked() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);
        transactionsOnLoan(lastDisbursal, sweep(12L, DISBURSED_ON, true));

        assertReachesTheUndo();
    }

    @Test
    void theParkedPoolIsRecomputedBeforeTheSummaryIsRefreshed() {
        when(loan.getCharges()).thenReturn(Set.of());
        when(loan.getLoanTransactions()).thenReturn(List.of());

        loanWritePlatformService.reverseExistingTransactionsTillLastDisbursal(loan, lastDisbursal);

        final InOrder order = inOrder(loan, loanBalanceService);
        order.verify(loan, calls(1)).recomputeTotalExcessPaymentAmountFromTransactions();
        order.verify(loanBalanceService).updateLoanSummaryDerivedFields(loan);
    }

    private void undo() {
        loanWritePlatformService.undoLastLoanDisbursal(LOAN_ID, mock(JsonCommand.class));
    }

    private void assertReachesTheUndo() {
        final IllegalStateException exception = assertThrows(IllegalStateException.class, this::undo);
        assertEquals(REACHED_THE_UNDO, exception.getMessage());
    }

    private void transactionsOnLoan(final LoanTransaction... transactions) {
        when(loan.getLoanTransactions()).thenReturn(List.of(transactions));
        when(loanTransactionRepository.findNonReversedMonetaryTransactionsByLoan(loan)).thenReturn(new ArrayList<>(List.of(transactions)));
    }

    private static LoanTransaction transaction(final Long id, final LocalDate date) {
        final LoanTransaction transaction = mock(LoanTransaction.class);
        when(transaction.getId()).thenReturn(id);
        when(transaction.getTransactionDate()).thenReturn(date);
        return transaction;
    }

    private static LoanTransaction sweep(final Long id, final LocalDate date, final boolean live) {
        final LoanTransaction sweep = transaction(id, date);
        when(sweep.isRepaymentFromExcessAmount()).thenReturn(true);
        when(sweep.isNotReversed()).thenReturn(live);
        when(sweep.isReversed()).thenReturn(!live);
        return sweep;
    }
}
