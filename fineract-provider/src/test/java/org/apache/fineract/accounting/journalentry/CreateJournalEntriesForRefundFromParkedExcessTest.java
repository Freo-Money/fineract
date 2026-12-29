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
package org.apache.fineract.accounting.journalentry;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import org.apache.fineract.accounting.closure.domain.GLClosure;
import org.apache.fineract.accounting.common.AccountingConstants.AccrualAccountsForLoan;
import org.apache.fineract.accounting.journalentry.data.LoanDTO;
import org.apache.fineract.accounting.journalentry.data.LoanTransactionDTO;
import org.apache.fineract.accounting.journalentry.data.TaxPaymentDTO;
import org.apache.fineract.accounting.journalentry.service.AccountingProcessorHelper;
import org.apache.fineract.accounting.journalentry.service.AccrualBasedAccountingProcessorForLoan;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.data.LoanTransactionEnumData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Journal entries of a refund on an active loan. A refund paid out of the parked excess carries its amount as the
 * excess payment portion and debits the parking liability; a refund without that portion debits the receivables it
 * reopens, as before. Both credit the fund source for the total.
 */
@ExtendWith(MockitoExtension.class)
class CreateJournalEntriesForRefundFromParkedExcessTest {

    private static final LocalDate DATE = LocalDate.of(2027, 1, 20);
    private static final Long OFFICE_ID = 1L;
    private static final Long LOAN_ID = 5L;
    private static final Long PRODUCT_ID = 3L;
    private static final Long PAYMENT_TYPE_ID = 7L;

    @Mock
    private AccountingProcessorHelper helper;
    @InjectMocks
    private AccrualBasedAccountingProcessorForLoan processor;

    private Office office;
    private LoanTransactionEnumData refundType;

    @BeforeEach
    void setUp() {
        office = Office.headOffice("Main Office", DATE, null);
        when(helper.getOfficeById(OFFICE_ID)).thenReturn(office);
        when(helper.getLatestClosureByBranch(OFFICE_ID)).thenReturn(mock(GLClosure.class));
        refundType = mock(LoanTransactionEnumData.class);
        when(refundType.isRefundForActiveLoans()).thenReturn(true);
    }

    @Test
    void aRefundOfParkedExcessDebitsTheParkingLiabilityAndCreditsTheFundSource() {
        final BigDecimal amount = new BigDecimal("2000.00");

        processor.createJournalEntriesForLoan(loan(refund(PAYMENT_TYPE_ID, amount, null, amount)));

        verify(helper, times(1)).createDebitJournalEntryForLoan(office, "INR", AccrualAccountsForLoan.EXCESS_PAYMENT_PARKING.getValue(),
                PRODUCT_ID, PAYMENT_TYPE_ID, LOAN_ID, "txn-1", DATE, amount);
        verify(helper, times(1)).createCreditJournalEntryForLoan(office, "INR", AccrualAccountsForLoan.FUND_SOURCE.getValue(), PRODUCT_ID,
                PAYMENT_TYPE_ID, LOAN_ID, "txn-1", DATE, amount);
        // Nothing else is debited: the refund reopens no receivable.
        verify(helper, times(1)).createDebitJournalEntryForLoan(any(), any(), anyInt(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aRefundOfParkedExcessWithoutAPaymentTypePostsTheSameLegs() {
        final BigDecimal amount = new BigDecimal("750.50");

        processor.createJournalEntriesForLoan(loan(refund(null, amount, null, amount)));

        verify(helper, times(1)).createDebitJournalEntryForLoan(office, "INR", AccrualAccountsForLoan.EXCESS_PAYMENT_PARKING.getValue(),
                PRODUCT_ID, null, LOAN_ID, "txn-1", DATE, amount);
        verify(helper, times(1)).createCreditJournalEntryForLoan(office, "INR", AccrualAccountsForLoan.FUND_SOURCE.getValue(), PRODUCT_ID,
                null, LOAN_ID, "txn-1", DATE, amount);
    }

    @Test
    void aRefundWithoutAParkedPortionNeverTouchesTheParkingLiability() {
        final BigDecimal amount = new BigDecimal("600.00");

        processor.createJournalEntriesForLoan(loan(refund(null, amount, amount, null)));

        verify(helper, times(1)).createDebitJournalEntryForLoan(office, "INR", AccrualAccountsForLoan.LOAN_PORTFOLIO.getValue(), PRODUCT_ID,
                null, LOAN_ID, "txn-1", DATE, amount);
        verify(helper, times(1)).createCreditJournalEntryForLoan(office, "INR", AccrualAccountsForLoan.FUND_SOURCE.getValue(), PRODUCT_ID,
                null, LOAN_ID, "txn-1", DATE, amount);
        verify(helper, never()).createDebitJournalEntryForLoan(any(), any(), eq(AccrualAccountsForLoan.EXCESS_PAYMENT_PARKING.getValue()),
                any(), any(), any(), any(), any(), any());
    }

    private LoanTransactionDTO refund(final Long paymentTypeId, final BigDecimal amount, final BigDecimal principal,
            final BigDecimal excessPayment) {
        return new LoanTransactionDTO(OFFICE_ID, paymentTypeId, "txn-1", DATE, refundType, amount, principal, null, null, null, null,
                excessPayment, false, Collections.emptyList(), Collections.emptyList(), false, "", null, null, null, null,
                Collections.<TaxPaymentDTO>emptyList());
    }

    private static LoanDTO loan(final LoanTransactionDTO transaction) {
        return new LoanDTO(LOAN_ID, PRODUCT_ID, OFFICE_ID, "INR", false, true, true, List.of(transaction), false, false, null, false, false,
                null, null);
    }
}
