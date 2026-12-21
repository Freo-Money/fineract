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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanTransactionValidator;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * A chargeback is refused on a loan with excess payment parking, whatever the repayment it targets: on these loans a
 * replay orders a chargeback after every transaction of its date, so a repayment posted after it on that date could be
 * split differently from how it was posted. Loans without parking keep the chargeback.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoanChargebackOnParkingLoanTest {

    private static final Long LOAN_ID = 1L;
    private static final Long TRANSACTION_ID = 55L;
    private static final String PASSED_THE_PARKING_CHECKS = "passed the parking checks";

    @Mock
    private LoanAssembler loanAssembler;
    @Mock
    private LoanTransactionValidator loanTransactionValidator;
    @Mock
    private LoanTransactionRepository loanTransactionRepository;
    @Mock
    private BusinessEventNotifierService businessEventNotifierService;

    @InjectMocks
    private LoanWritePlatformServiceJpaRepositoryImpl loanWritePlatformService;

    private LoanProductRelatedDetail detail;
    private Money parkedByTheRepayment;
    private JsonCommand command;

    @BeforeEach
    void setUp() {
        detail = mock(LoanProductRelatedDetail.class);
        final Loan loan = mock(Loan.class);
        when(loan.getLoanProductRelatedDetail()).thenReturn(detail);
        parkedByTheRepayment = mock(Money.class);
        final LoanTransaction repayment = mock(LoanTransaction.class);
        when(repayment.isTypeAllowedForChargeback()).thenReturn(true);
        when(repayment.getLoan()).thenReturn(loan);
        when(repayment.getExcessPayment(any())).thenReturn(parkedByTheRepayment);
        command = mock(JsonCommand.class);
        when(command.entityId()).thenReturn(TRANSACTION_ID);
        when(command.getLoanId()).thenReturn(LOAN_ID);
        when(loanTransactionRepository.findByIdAndLoanId(TRANSACTION_ID, LOAN_ID)).thenReturn(Optional.of(repayment));
        // The chargeback itself is not under test: loading the loan is the first step after the parking checks.
        when(loanAssembler.assembleFrom(LOAN_ID)).thenThrow(new IllegalStateException(PASSED_THE_PARKING_CHECKS));
    }

    @Test
    void chargebackIsRefusedOnAParkingLoan() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        when(parkedByTheRepayment.isGreaterThanZero()).thenReturn(false);

        final GeneralPlatformDomainRuleException exception = assertThrows(GeneralPlatformDomainRuleException.class, this::chargeback);

        assertEquals("error.msg.loan.chargeback.not.allowed.on.excess.parking.loan", exception.getGlobalisationMessageCode());
        verifyNoInteractions(loanAssembler, businessEventNotifierService);
    }

    @Test
    void aRepaymentThatParkedMoneyKeepsItsOwnRefusal() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        when(parkedByTheRepayment.isGreaterThanZero()).thenReturn(true);

        final GeneralPlatformDomainRuleException exception = assertThrows(GeneralPlatformDomainRuleException.class, this::chargeback);

        assertEquals("error.msg.loan.chargeback.not.allowed.on.parked.repayment", exception.getGlobalisationMessageCode());
    }

    @Test
    void aLoanWithoutParkingKeepsTheChargeback() {
        when(detail.isEnableExcessPaymentParking()).thenReturn(false);
        when(parkedByTheRepayment.isGreaterThanZero()).thenReturn(false);

        final IllegalStateException exception = assertThrows(IllegalStateException.class, this::chargeback);

        assertEquals(PASSED_THE_PARKING_CHECKS, exception.getMessage());
    }

    private void chargeback() {
        loanWritePlatformService.chargebackLoanTransaction(LOAN_ID, TRANSACTION_ID, command);
    }
}
