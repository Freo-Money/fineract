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
package org.apache.fineract.portfolio.loanproduct.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import org.apache.fineract.accounting.common.AccountingRuleType;
import org.apache.fineract.accounting.producttoaccountmapping.domain.ProductToGLAccountMappingRepository;
import org.apache.fineract.accounting.producttoaccountmapping.service.ProductToGLAccountMappingHelper;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.portfolio.common.domain.PeriodFrequencyType;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleTransactionProcessorFactory;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleProcessingType;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleType;
import org.apache.fineract.portfolio.loanproduct.domain.AdvancedPaymentAllocationsJsonParser;
import org.apache.fineract.portfolio.loanproduct.domain.AdvancedPaymentAllocationsValidator;
import org.apache.fineract.portfolio.loanproduct.domain.InterestCalculationPeriodMethod;
import org.apache.fineract.portfolio.loanproduct.domain.InterestMethod;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.apache.fineract.portfolio.loanproduct.domain.RepaymentStartDateType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A product cannot leave accrual-periodic accounting while it has loans with excess payment parking that can still post
 * parked money: every other accounting rule journals parked cash nowhere or fails. That covers each status a loan can
 * come back from, not only the open ones.
 */
class LoanProductParkingAccountingRuleChangeTest {

    private static final Long PRODUCT_ID = 7L;
    private static final String RULE_CHANGE_REFUSED = "validation.msg.loanproduct.accountingRule.not.allowed.while.loans.have.excess.payment.parking";

    private LoanRepository loanRepository;
    private LoanProduct loanProduct;
    private LoanProductDataValidator validator;

    @BeforeEach
    void setUp() {
        loanRepository = mock(LoanRepository.class);
        // The stored values an update that names only the accounting rule is checked against.
        final LoanProductRelatedDetail detail = mock(LoanProductRelatedDetail.class);
        when(detail.getInterestCalculationPeriodMethod()).thenReturn(InterestCalculationPeriodMethod.SAME_AS_REPAYMENT_PERIOD);
        when(detail.getInterestMethod()).thenReturn(InterestMethod.DECLINING_BALANCE);
        when(detail.getInterestPeriodFrequencyType()).thenReturn(PeriodFrequencyType.MONTHS);
        when(detail.getLoanScheduleType()).thenReturn(LoanScheduleType.CUMULATIVE);
        when(detail.getLoanScheduleProcessingType()).thenReturn(LoanScheduleProcessingType.HORIZONTAL);
        loanProduct = mock(LoanProduct.class);
        when(loanProduct.getLoanProductRelatedDetail()).thenReturn(detail);
        when(loanProduct.getRepaymentStartDateType()).thenReturn(RepaymentStartDateType.DISBURSEMENT_DATE);
        when(loanProduct.getId()).thenReturn(PRODUCT_ID);
        when(loanProduct.getAccountingRule()).thenReturn(AccountingRuleType.ACCRUAL_PERIODIC);
        validator = new LoanProductDataValidator(new FromJsonHelper(), mock(LoanRepaymentScheduleTransactionProcessorFactory.class),
                mock(AdvancedPaymentAllocationsJsonParser.class), mock(AdvancedPaymentAllocationsValidator.class),
                mock(ProductToGLAccountMappingHelper.class), mock(ProductToGLAccountMappingRepository.class), loanRepository);
    }

    @Test
    void theStatusesCheckedCoverEveryStatusALoanCanComeBackFrom() {
        final Set<LoanStatus> checked = EnumSet.copyOf(LoanProductDataValidator.PARKING_STATUSES_BLOCKING_ACCOUNTING_RULE_CHANGE);

        // Everything except the final statuses (and the placeholder for an unknown value).
        final Set<LoanStatus> finalStatuses = EnumSet.of(LoanStatus.INVALID, LoanStatus.REJECTED, LoanStatus.WITHDRAWN_BY_CLIENT,
                LoanStatus.CLOSED_SOLD);
        assertEquals(EnumSet.complementOf(EnumSet.copyOf(finalStatuses)), checked);
        // The two closed statuses the lifecycle reopens when one of the loan's transactions is reversed, and the two
        // transfer statuses.
        assertTrue(checked.containsAll(Set.of(LoanStatus.TRANSFER_IN_PROGRESS, LoanStatus.TRANSFER_ON_HOLD, LoanStatus.CLOSED_WRITTEN_OFF,
                LoanStatus.CLOSED_RESCHEDULE_OUTSTANDING_AMOUNT)));
    }

    @Test
    void leavingAccrualPeriodicIsRefusedWhileSuchALoanExists() {
        when(loanRepository.countLoansWithExcessPaymentParking(eq(PRODUCT_ID), anyCollection())).thenReturn(1L);

        final PlatformApiDataValidationException exception = assertThrows(PlatformApiDataValidationException.class,
                () -> validator.validateForUpdate(changeAccountingRuleTo(AccountingRuleType.CASH_BASED), loanProduct));

        assertTrue(codesOf(exception).contains(RULE_CHANGE_REFUSED), () -> "errors were " + codesOf(exception));
        @SuppressWarnings("unchecked")
        final ArgumentCaptor<Collection<LoanStatus>> statuses = ArgumentCaptor.forClass(Collection.class);
        verify(loanRepository).countLoansWithExcessPaymentParking(eq(PRODUCT_ID), statuses.capture());
        assertEquals(EnumSet.copyOf(LoanProductDataValidator.PARKING_STATUSES_BLOCKING_ACCOUNTING_RULE_CHANGE),
                EnumSet.copyOf(statuses.getValue()));
    }

    @Test
    void leavingAccrualPeriodicIsNotRefusedForThisReasonWithoutSuchALoan() {
        when(loanRepository.countLoansWithExcessPaymentParking(eq(PRODUCT_ID), anyCollection())).thenReturn(0L);

        // Other rules of the update still apply to this bare request; only this refusal must be absent.
        assertFalse(errorCodes(() -> validator.validateForUpdate(changeAccountingRuleTo(AccountingRuleType.CASH_BASED), loanProduct))
                .contains(RULE_CHANGE_REFUSED));
        verify(loanRepository).countLoansWithExcessPaymentParking(eq(PRODUCT_ID), anyCollection());
    }

    @Test
    void stayingOnAccrualPeriodicDoesNotCountLoans() {
        assertFalse(errorCodes(() -> validator.validateForUpdate(changeAccountingRuleTo(AccountingRuleType.ACCRUAL_PERIODIC), loanProduct))
                .contains(RULE_CHANGE_REFUSED));
        verify(loanRepository, never()).countLoansWithExcessPaymentParking(any(), any());
    }

    private static JsonCommand changeAccountingRuleTo(final AccountingRuleType rule) {
        final JsonCommand command = mock(JsonCommand.class);
        // The amounts are sent so the update is checked against the request, not against the (mocked) stored product.
        when(command.json()).thenReturn("{\"locale\":\"en\",\"accountingRule\":" + rule.getValue()
                + ",\"principal\":10000,\"minPrincipal\":1000,\"maxPrincipal\":100000"
                + ",\"numberOfRepayments\":12,\"minNumberOfRepayments\":1,\"maxNumberOfRepayments\":60"
                + ",\"interestRatePerPeriod\":12,\"minInterestRatePerPeriod\":1,\"maxInterestRatePerPeriod\":36}");
        return command;
    }

    private static Set<String> errorCodes(final Runnable validation) {
        try {
            validation.run();
            return Set.of();
        } catch (final PlatformApiDataValidationException exception) {
            return codesOf(exception);
        }
    }

    private static Set<String> codesOf(final PlatformApiDataValidationException exception) {
        return exception.getErrors().stream().map(ApiParameterError::getUserMessageGlobalisationCode)
                .collect(java.util.stream.Collectors.toSet());
    }
}
