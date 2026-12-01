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
package org.apache.fineract.portfolio.loanaccount.domain;

import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.LoanRepaymentScheduleTransactionProcessor;

/**
 * Global 'installment-due-window-days' (N): for a customer REPAYMENT dated T, every installment with
 * {@code dueDate - N <= T <= dueDate} is treated as due and joins the strategy's overdue/due passes, in date order.
 *
 * <p>
 * N is frozen on the transaction when it is posted ({@link #daysToStamp}) and stored as {@code dueWindowDays}. Replays
 * never read the configuration: they use the stored value. Transactions with no stored value - including every
 * transaction posted before this feature - are processed exactly as before.
 */
public final class InstallmentDueWindow {

    private InstallmentDueWindow() {}

    /**
     * N to freeze on a customer repayment when it is posted: the configured value, or {@code null} (nothing stored)
     * when the setting is disabled, the loan's strategy does not support the window or the loan uses interest
     * recalculation.
     */
    public static Integer daysToStamp(final Loan loan, final LoanRepaymentScheduleTransactionProcessor processor,
            final long configuredDays) {
        if (configuredDays <= 0 || loan == null || processor == null || !processor.isInstallmentDueWindowApplicable()
                || loan.isInterestRecalculationEnabled()) {
            return null;
        }
        return Math.toIntExact(configuredDays);
    }

    /**
     * Whether {@code installment} is inside the due window of {@code transaction}: a REPAYMENT with a frozen N &gt; 0,
     * on a loan without interest recalculation, and {@code dueDate - N <= transactionDate <= dueDate}.
     */
    public static boolean isInDueWindow(final LoanRepaymentScheduleInstallment installment, final LoanTransaction transaction) {
        if (installment == null || transaction == null || installment.getDueDate() == null) {
            return false;
        }
        final Integer days = transaction.getDueWindowDays();
        if (days == null || days <= 0 || !LoanTransactionType.REPAYMENT.equals(transaction.getTypeOf())) {
            return false;
        }
        final Loan loan = transaction.getLoan();
        if (loan != null && loan.isInterestRecalculationEnabled()) {
            return false;
        }
        final LocalDate transactionDate = transaction.getTransactionDate();
        final LocalDate dueDate = installment.getDueDate();
        return !DateUtils.isAfter(transactionDate, dueDate) && !DateUtils.isBefore(transactionDate, dueDate.minusDays(days));
    }
}
