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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNotNull;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.portfolio.loanaccount.data.PaidInAdvanceData;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidPaidInAdvanceAmountException;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanRefundValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanTransactionValidator;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetail;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetailRepository;
import org.apache.fineract.portfolio.paymentdetail.service.PaymentDetailWritePlatformService;
import org.apache.fineract.portfolio.paymentdetail.service.PaymentDetailWritePlatformServiceJpaRepositoryImpl;
import org.apache.fineract.portfolio.paymenttype.domain.PaymentType;
import org.apache.fineract.portfolio.paymenttype.domain.PaymentTypeRepositoryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * refundByCash: on a loan with excess payment parking the refund is paid out of the parked excess, so it skips the
 * paid-in-advance cap and goes to the parked-excess entry point; on any other loan it is the refund it always was. The
 * payment detail is saved on both when a payment type is sent.
 */
@ExtendWith(MockitoExtension.class)
class LoanRefundFromParkedExcessRoutingTest {

    private static final Long LOAN_ID = 1L;
    private static final LocalDate DATE = LocalDate.of(2027, 1, 20);
    private static final BigDecimal AMOUNT = BigDecimal.valueOf(1000);

    @Mock
    private LoanTransactionValidator loanTransactionValidator;
    @Mock
    private LoanRefundValidator loanRefundValidator;
    @Mock
    private LoanRepositoryWrapper loanRepositoryWrapper;
    @Mock
    private LoanReadPlatformService loanReadPlatformService;
    @Mock
    private LoanAccountDomainService loanAccountDomainService;
    @Mock
    private PaymentDetailWritePlatformService paymentDetailWritePlatformService;
    @Mock
    private ExternalIdFactory externalIdFactory;

    @InjectMocks
    private LoanWritePlatformServiceJpaRepositoryImpl loanWritePlatformService;

    private JsonCommand command;
    private LoanProductRelatedDetail detail;

    @BeforeEach
    void setUp() {
        command = mock(JsonCommand.class);
        lenient().when(command.localDateValueOfParameterNamed("transactionDate")).thenReturn(DATE);
        lenient().when(command.bigDecimalValueOfParameterNamed("transactionAmount")).thenReturn(AMOUNT);
        final Loan loan = mock(Loan.class);
        detail = mock(LoanProductRelatedDetail.class);
        lenient().when(loan.getLoanProductRelatedDetail()).thenReturn(detail);
        lenient().when(loanRepositoryWrapper.findOneWithNotFoundDetection(LOAN_ID)).thenReturn(loan);
        final LoanTransaction refund = mock(LoanTransaction.class);
        lenient().when(loanAccountDomainService.makeRefundFromParkedExcess(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(refund);
        lenient().when(loanAccountDomainService.makeRefundForActiveLoan(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(refund);
    }

    @Test
    void aParkingLoanRefundsFromTheParkedExcessWithoutThePaidInAdvanceCap() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(true);

        loanWritePlatformService.makeLoanRefund(LOAN_ID, command);

        verify(loanAccountDomainService).makeRefundFromParkedExcess(eq(LOAN_ID), any(), eq(DATE), eq(AMOUNT), isNull(), any(), any());
        verify(loanAccountDomainService, never()).makeRefundForActiveLoan(any(), any(), any(), any(), any(), any(), any());
        verify(loanReadPlatformService, never()).retrieveTotalPaidInAdvance(any(), any());
    }

    @Test
    void aLoanWithoutParkingRefundsWhatIsPaidInAdvanceAsBefore() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);
        when(loanReadPlatformService.retrieveTotalPaidInAdvance(LOAN_ID, DATE)).thenReturn(new PaidInAdvanceData(AMOUNT));

        loanWritePlatformService.makeLoanRefund(LOAN_ID, command);

        verify(loanAccountDomainService).makeRefundForActiveLoan(eq(LOAN_ID), any(), eq(DATE), eq(AMOUNT), isNull(), any(), any());
        verify(loanAccountDomainService, never()).makeRefundFromParkedExcess(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aLoanWithoutParkingKeepsThePaidInAdvanceCap() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);
        when(loanReadPlatformService.retrieveTotalPaidInAdvance(LOAN_ID, DATE)).thenReturn(new PaidInAdvanceData(BigDecimal.valueOf(500)));

        assertThrows(InvalidPaidInAdvanceAmountException.class, () -> loanWritePlatformService.makeLoanRefund(LOAN_ID, command));

        verify(loanAccountDomainService, never()).makeRefundForActiveLoan(any(), any(), any(), any(), any(), any(), any());
        verify(loanAccountDomainService, never()).makeRefundFromParkedExcess(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void thePaymentDetailIsHandedToTheRefundOnBothKindsOfLoan() {
        final PaymentDetail paymentDetail = mock(PaymentDetail.class);
        when(paymentDetailWritePlatformService.createAndPersistPaymentDetail(same(command), any())).thenReturn(paymentDetail);

        when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        loanWritePlatformService.makeLoanRefund(LOAN_ID, command);
        verify(loanAccountDomainService).makeRefundFromParkedExcess(eq(LOAN_ID), any(), eq(DATE), eq(AMOUNT), same(paymentDetail), any(),
                any());

        when(detail.isEnableExcessPaymentParking()).thenReturn(false);
        when(loanReadPlatformService.retrieveTotalPaidInAdvance(LOAN_ID, DATE)).thenReturn(new PaidInAdvanceData(AMOUNT));
        loanWritePlatformService.makeLoanRefund(LOAN_ID, command);
        verify(loanAccountDomainService).makeRefundForActiveLoan(eq(LOAN_ID), any(), eq(DATE), eq(AMOUNT), same(paymentDetail), any(),
                any());
    }

    @Test
    void aRefundStoresPaymentFieldsOnlyWhenAPaymentTypeIsSent() {
        // The real payment detail service behind the mock: it is what writes the payment fields into the stored command
        // result, and a mock of it would write none whatever the refund sends.
        final PaymentTypeRepositoryWrapper paymentTypes = mock(PaymentTypeRepositoryWrapper.class);
        final PaymentDetailRepository paymentDetails = mock(PaymentDetailRepository.class);
        when(paymentDetails.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        final PaymentType paymentType = mock(PaymentType.class);
        when(paymentType.getId()).thenReturn(7L);
        when(paymentTypes.findOneWithNotFoundDetection(7L)).thenReturn(paymentType);
        final PaymentDetailWritePlatformService real = new PaymentDetailWritePlatformServiceJpaRepositoryImpl(paymentDetails, paymentTypes);
        when(paymentDetailWritePlatformService.createAndPersistPaymentDetail(any(), any()))
                .thenAnswer(call -> real.createAndPersistPaymentDetail(call.getArgument(0), call.getArgument(1)));
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);
        when(loanReadPlatformService.retrieveTotalPaidInAdvance(LOAN_ID, DATE)).thenReturn(new PaidInAdvanceData(AMOUNT));

        // No payment type: the stored command result is what it was before payment details were saved on refunds, and
        // the refund gets no payment detail.
        lenient().when(command.longValueOfParameterNamed("paymentTypeId")).thenReturn(null);
        final CommandProcessingResult without = loanWritePlatformService.makeLoanRefund(LOAN_ID, command);

        assertFalse(without.getChanges().containsKey("paymentTypeId"), () -> String.valueOf(without.getChanges()));
        verify(loanAccountDomainService).makeRefundForActiveLoan(eq(LOAN_ID), any(), eq(DATE), eq(AMOUNT), isNull(), any(), any());
        verify(paymentDetails, never()).saveAndFlush(any());

        lenient().when(command.longValueOfParameterNamed("paymentTypeId")).thenReturn(7L);
        lenient().when(command.stringValueOfParameterNamed("receiptNumber")).thenReturn("UTR-1");

        final CommandProcessingResult with = loanWritePlatformService.makeLoanRefund(LOAN_ID, command);

        assertEquals(7L, with.getChanges().get("paymentTypeId"), () -> String.valueOf(with.getChanges()));
        assertEquals("UTR-1", with.getChanges().get("receiptNumber"), () -> String.valueOf(with.getChanges()));
        verify(paymentDetails).saveAndFlush(any());
        verify(loanAccountDomainService).makeRefundForActiveLoan(eq(LOAN_ID), any(), eq(DATE), eq(AMOUNT), isNotNull(), any(), any());
    }
}
