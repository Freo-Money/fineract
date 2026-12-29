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
package org.apache.fineract.portfolio.account.service;

import static org.apache.fineract.portfolio.account.AccountDetailConstants.fromAccountIdParamName;
import static org.apache.fineract.portfolio.account.AccountDetailConstants.toAccountIdParamName;
import static org.apache.fineract.portfolio.account.api.AccountTransfersApiConstants.transferAmountParamName;
import static org.apache.fineract.portfolio.account.api.AccountTransfersApiConstants.transferDateParamName;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Locale;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.portfolio.account.data.AccountTransfersDataValidator;
import org.apache.fineract.portfolio.account.domain.AccountTransferAssembler;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetailRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetails;
import org.apache.fineract.portfolio.loanaccount.data.PaidInAdvanceData;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidPaidInAdvanceAmountException;
import org.apache.fineract.portfolio.loanaccount.service.LoanAssembler;
import org.apache.fineract.portfolio.loanaccount.service.LoanReadPlatformService;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountAssembler;
import org.apache.fineract.portfolio.savings.service.SavingsAccountDomainService;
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
 * A loan with excess payment parking refunds out of its parked excess, through refundByCash. refundByTransfer refunds
 * what is paid on later installments instead, which on such a loan is a charge that was already due there, so it is
 * refused on these loans. A loan without parking is refunded by transfer as before.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AccountTransfersRefundByTransferWithParkedExcessTest {

    private static final Long LOAN_ID = 7L;
    private static final Long SAVINGS_ID = 9L;
    private static final LocalDate TRANSFER_DATE = LocalDate.of(2027, 1, 25);
    private static final BigDecimal AMOUNT = new BigDecimal("200");

    @Mock
    private AccountTransfersDataValidator accountTransfersDataValidator;
    @Mock
    private AccountTransferAssembler accountTransferAssembler;
    @Mock
    private SavingsAccountAssembler savingsAccountAssembler;
    @Mock
    private SavingsAccountDomainService savingsAccountDomainService;
    @Mock
    private LoanAssembler loanAccountAssembler;
    @Mock
    private LoanAccountDomainService loanAccountDomainService;
    @Mock
    private AccountTransferDetailRepository accountTransferDetailRepository;
    @Mock
    private LoanReadPlatformService loanReadPlatformService;
    @Mock
    private ExternalIdFactory externalIdFactory;

    @InjectMocks
    private AccountTransfersWritePlatformServiceImpl accountTransfersWritePlatformService;

    private JsonCommand command;
    private LoanProductRelatedDetail detail;

    @BeforeEach
    void setUp() {
        command = mock(JsonCommand.class);
        when(command.localDateValueOfParameterNamed(transferDateParamName)).thenReturn(TRANSFER_DATE);
        when(command.bigDecimalValueOfParameterNamed(transferAmountParamName)).thenReturn(AMOUNT);
        when(command.extractLocale()).thenReturn(Locale.ENGLISH);
        when(command.dateFormat()).thenReturn("dd MMMM yyyy");
        when(command.longValueOfParameterNamed(fromAccountIdParamName)).thenReturn(LOAN_ID);
        when(command.longValueOfParameterNamed(toAccountIdParamName)).thenReturn(SAVINGS_ID);

        final Loan loan = mock(Loan.class);
        detail = mock(LoanProductRelatedDetail.class);
        when(loan.getLoanProductRelatedDetail()).thenReturn(detail);
        when(loanAccountAssembler.assembleFrom(LOAN_ID)).thenReturn(loan);

        final AccountTransferDetails transferDetails = mock(AccountTransferDetails.class);
        when(transferDetails.getId()).thenReturn(5L);
        when(accountTransferAssembler.assembleLoanToSavingsTransfer(any(JsonCommand.class), any(), any(), any(), any()))
                .thenReturn(transferDetails);
    }

    @Test
    void aTransferRefundOnALoanWithExcessPaymentParkingIsRefusedBeforeAnythingIsRefunded() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        // Even with a paid charge on a later installment, which the paid-in-advance cap would let through.
        when(loanReadPlatformService.retrieveTotalPaidInAdvance(LOAN_ID, TRANSFER_DATE)).thenReturn(new PaidInAdvanceData(AMOUNT));

        final GeneralPlatformDomainRuleException refusal = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> accountTransfersWritePlatformService.refundByTransfer(command));

        assertEquals("error.msg.loan.refund.by.transfer.not.supported.with.excess.parking", refusal.getGlobalisationMessageCode());
        // The request is still validated first, as for every loan.
        verify(accountTransfersDataValidator).validateRefundByTransfer(command);
        verifyNoInteractions(loanReadPlatformService, loanAccountDomainService, savingsAccountAssembler, savingsAccountDomainService,
                accountTransferDetailRepository);
    }

    @Test
    void aTransferRefundOnALoanWithoutParkingGoesThroughAsBefore() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);
        when(loanReadPlatformService.retrieveTotalPaidInAdvance(LOAN_ID, TRANSFER_DATE)).thenReturn(new PaidInAdvanceData(AMOUNT));
        final LoanTransaction refund = mock(LoanTransaction.class);
        when(loanAccountDomainService.makeRefundForActiveLoan(eq(LOAN_ID), any(), eq(TRANSFER_DATE), eq(AMOUNT), isNull(), isNull(),
                any())).thenReturn(refund);

        final CommandProcessingResult result = accountTransfersWritePlatformService.refundByTransfer(command);

        assertEquals(5L, result.getResourceId());
        assertEquals(SAVINGS_ID, result.getSavingsId());
        final InOrder order = inOrder(loanReadPlatformService, loanAccountDomainService, savingsAccountDomainService);
        order.verify(loanReadPlatformService).retrieveTotalPaidInAdvance(LOAN_ID, TRANSFER_DATE);
        order.verify(loanAccountDomainService).makeRefundForActiveLoan(eq(LOAN_ID), any(), eq(TRANSFER_DATE), eq(AMOUNT), isNull(),
                isNull(), any());
        order.verify(savingsAccountDomainService).handleDeposit(any(), any(), eq(TRANSFER_DATE), eq(AMOUNT), isNull(), anyBoolean(),
                anyBoolean(), anyBoolean());
    }

    @Test
    void aTransferRefundOnALoanWithoutParkingIsStillCappedAtWhatIsPaidInAdvance() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);
        when(loanReadPlatformService.retrieveTotalPaidInAdvance(LOAN_ID, TRANSFER_DATE)).thenReturn(new PaidInAdvanceData(BigDecimal.ZERO));

        assertThrows(InvalidPaidInAdvanceAmountException.class, () -> accountTransfersWritePlatformService.refundByTransfer(command));

        verifyNoInteractions(loanAccountDomainService, savingsAccountDomainService);
    }
}
