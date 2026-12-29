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
package org.apache.fineract.portfolio.loanaccount.service.adjustment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.MathUtil;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanAdjustTransactionBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanBalanceChangedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.api.LoanApiConstants;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanBuyDownFeeBalance;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCapitalizedIncomeBalance;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanEvent;
import org.apache.fineract.portfolio.loanaccount.domain.LoanLifecycleStateMachine;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallmentRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRelationTypeEnum;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidLoanTransactionTypeException;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleType;
import org.apache.fineract.portfolio.loanaccount.repository.LoanBuyDownFeeBalanceRepository;
import org.apache.fineract.portfolio.loanaccount.repository.LoanCapitalizedIncomeBalanceRepository;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanChargeValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanTransactionValidator;
import org.apache.fineract.portfolio.loanaccount.service.LoanAccrualsProcessingService;
import org.apache.fineract.portfolio.loanaccount.service.LoanBalanceService;
import org.apache.fineract.portfolio.loanaccount.service.LoanDownPaymentHandlerService;
import org.apache.fineract.portfolio.loanaccount.service.LoanJournalEntryPoster;
import org.apache.fineract.portfolio.loanaccount.service.LoanUniqueConstraintViolationMatcher;
import org.apache.fineract.portfolio.loanaccount.service.LoanUtilService;
import org.apache.fineract.portfolio.loanaccount.service.ReprocessLoanTransactionsService;
import org.apache.fineract.portfolio.note.domain.Note;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetail;
import org.apache.fineract.portfolio.paymentdetail.service.PaymentDetailWritePlatformService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Component;

@Slf4j
@RequiredArgsConstructor
@Component
public class LoanAdjustmentServiceImpl implements LoanAdjustmentService {

    private final LoanTransactionValidator loanTransactionValidator;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanAccountDomainService loanAccountDomainService;
    private final NoteRepository noteRepository;
    private final LoanTransactionRepository loanTransactionRepository;
    private final PaymentDetailWritePlatformService paymentDetailWritePlatformService;
    private final AccountTransfersWritePlatformService accountTransfersWritePlatformService;
    private final BusinessEventNotifierService businessEventNotifierService;
    private final LoanUtilService loanUtilService;
    private final LoanRepaymentScheduleInstallmentRepository loanRepaymentScheduleInstallmentRepository;
    private final LoanLifecycleStateMachine loanLifecycleStateMachine;
    private final LoanDownPaymentHandlerService loanDownPaymentHandlerService;
    private final LoanAccrualsProcessingService loanAccrualsProcessingService;
    private final LoanChargeValidator loanChargeValidator;
    private final LoanJournalEntryPoster journalEntryPoster;
    private final LoanBalanceService loanBalanceService;
    private final ReprocessLoanTransactionsService reprocessLoanTransactionsService;
    private final LoanCapitalizedIncomeBalanceRepository loanCapitalizedIncomeBalanceRepository;
    private final LoanBuyDownFeeBalanceRepository loanBuyDownFeeBalanceRepository;

    @Override
    public CommandProcessingResult adjustLoanTransaction(Loan loan, LoanTransaction transactionToAdjust, LoanAdjustmentParameter parameter,
            Long commandId, Map<String, Object> changes) {
        LocalDate transactionDate = parameter.getTransactionDate();
        BigDecimal transactionAmount = parameter.getTransactionAmount();
        PaymentDetail paymentDetail = parameter.getPaymentDetail();
        ExternalId txnExternalId = parameter.getTxnExternalId();
        ExternalId reversalTxnExternalId = parameter.getReversalTxnExternalId();
        String noteText = parameter.getNoteText();

        final Money transactionAmountAsMoney = Money.of(loan.getCurrency(), transactionAmount);
        // A sweep from the parked-excess pool is system generated and funded only by that pool; a user-supplied
        // replacement amount would draw money that was never parked. It can only be reversed.
        if (transactionToAdjust.isRepaymentFromExcessAmount() && transactionAmountAsMoney.isGreaterThanZero()) {
            throw new InvalidLoanTransactionTypeException("transaction", "excess.repayment.adjustment.not.allowed",
                    "A 'Repayment From Excess Amount' transaction can only be reversed, not adjusted to a different amount.");
        }
        LoanTransaction newTransactionDetail = LoanTransaction.repaymentType(transactionToAdjust.getTypeOf(), loan.getOffice(),
                transactionAmountAsMoney, paymentDetail, transactionDate, txnExternalId, transactionToAdjust.getChargeRefundChargeType());
        if (transactionToAdjust.isInterestWaiver()) {
            Money unrecognizedIncome = transactionAmountAsMoney.zero();
            Money interestComponent = transactionAmountAsMoney;
            if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
                Money receivableInterest = loanBalanceService.getReceivableInterest(loan, transactionDate);
                if (transactionAmountAsMoney.isGreaterThan(receivableInterest)) {
                    interestComponent = receivableInterest;
                    unrecognizedIncome = transactionAmountAsMoney.minus(receivableInterest);
                }
            }
            newTransactionDetail = LoanTransaction.waiver(loan.getOffice(), loan, transactionAmountAsMoney, transactionDate,
                    interestComponent, unrecognizedIncome, txnExternalId);
        }
        if (transactionToAdjust.isChargesWaiver()) {
            transactionToAdjust.getLoanChargesPaid().forEach(loanChargePaidBy -> {
                LoanCharge loanCharge = loanChargePaidBy.getLoanCharge();
                MonetaryCurrency currency = loanCharge.getLoan().getCurrency();

                Integer installmentNumber = loanChargePaidBy.getInstallmentNumber();

                loanCharge.undoWaive(currency, installmentNumber);
            });
        }

        if (transactionToAdjust.isCapitalizedIncome()) {
            if (newTransactionDetail.isNotZero()) {
                throw new InvalidLoanTransactionTypeException("transaction", "capitalizedIncome.cannot.be.adjusted",
                        "Capitalized income transaction cannot be adjusted");
            }

            LoanCapitalizedIncomeBalance capitalizedIncomeBalance = loanCapitalizedIncomeBalanceRepository
                    .findByLoanIdAndLoanTransactionIdAndDeletedFalseAndClosedFalse(loan.getId(), transactionToAdjust.getId());
            if (MathUtil.isGreaterThanZero(capitalizedIncomeBalance.getAmountAdjustment())) {
                throw new InvalidLoanTransactionTypeException("transaction", "capitalizedIncome.cannot.be.reversed.when.adjusted",
                        "Capitalized income transaction cannot be reversed when non-reversed adjustment exists for it.");
            }
            capitalizedIncomeBalance.setDeleted(true);
            loanCapitalizedIncomeBalanceRepository.saveAndFlush(capitalizedIncomeBalance);
        }
        if (transactionToAdjust.isCapitalizedIncomeAdjustment()) {
            if (newTransactionDetail.isNotZero()) {
                throw new InvalidLoanTransactionTypeException("transaction", "capitalizedIncomeAdjustment.cannot.be.adjusted",
                        "Capitalized income adjustment transaction cannot be adjusted");
            }

            LoanCapitalizedIncomeBalance capitalizedIncomeBalance = loanCapitalizedIncomeBalanceRepository
                    .findBalanceForAdjustment(transactionToAdjust.getId());

            capitalizedIncomeBalance
                    .setAmountAdjustment(capitalizedIncomeBalance.getAmountAdjustment().subtract(transactionToAdjust.getAmount()));
            capitalizedIncomeBalance
                    .setUnrecognizedAmount(capitalizedIncomeBalance.getUnrecognizedAmount().add(transactionToAdjust.getAmount()));
        }
        if (transactionToAdjust.isBuyDownFee()) {
            if (newTransactionDetail.isNotZero()) {
                throw new InvalidLoanTransactionTypeException("transaction", "buy.down.fee.cannot.be.adjusted",
                        "Buy down fee transaction cannot be adjusted");
            }

            LoanBuyDownFeeBalance buyDownFeeBalance = loanBuyDownFeeBalanceRepository
                    .findByLoanIdAndLoanTransactionIdAndDeletedFalseAndClosedFalse(loan.getId(), transactionToAdjust.getId());

            if (MathUtil.isGreaterThanZero(buyDownFeeBalance.getAmountAdjustment())) {
                throw new InvalidLoanTransactionTypeException("transaction", "buy.down.fee.cannot.be.reversed.when.adjusted",
                        "Buy down fee transaction cannot be reversed when non-reversed adjustment exists for it.");
            }
            buyDownFeeBalance.setDeleted(true);
            loanBuyDownFeeBalanceRepository.saveAndFlush(buyDownFeeBalance);
        }
        if (transactionToAdjust.isBuyDownFeeAdjustment()) {
            if (newTransactionDetail.isNotZero()) {
                throw new InvalidLoanTransactionTypeException("transaction", "buy.down.fee.adjustment.cannot.be.adjusted",
                        "Buy down fee adjustment transaction cannot be adjusted");
            }
            LoanBuyDownFeeBalance buyDownFeeBalance = loanBuyDownFeeBalanceRepository.findBalanceForAdjustment(transactionToAdjust.getId());

            buyDownFeeBalance.setAmountAdjustment(buyDownFeeBalance.getAmountAdjustment().subtract(transactionToAdjust.getAmount()));
            buyDownFeeBalance.setUnrecognizedAmount(buyDownFeeBalance.getUnrecognizedAmount().add(transactionToAdjust.getAmount()));
        }

        // Reversal only. Restating a refund to a different amount would have to un-allocate against a schedule that the
        // original refund already reopened, and the replay order that produces is not well defined. Reversing and
        // posting a fresh refund reaches the same place through two steps that each behave predictably.
        if (transactionToAdjust.isRefundForActiveLoan() && newTransactionDetail.isNotZero()) {
            throw new InvalidLoanTransactionTypeException("transaction", "refund.cannot.be.adjusted",
                    "Refund transaction cannot be adjusted. Reverse it with a zero transaction amount, then post a new refund for the corrected amount.");
        }

        LocalDate recalculateFrom = null;

        if (loan.isInterestBearingAndInterestRecalculationEnabled()) {
            recalculateFrom = DateUtils.isAfter(transactionToAdjust.getTransactionDate(), transactionDate) ? transactionDate
                    : transactionToAdjust.getTransactionDate();
        }

        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        loanTransactionValidator.validateTransactionDateNotBeforeLastUserTransactionDate(loan, transactionDate, transactionToAdjust);

        HolidayDetailDTO holidayDetailDTO = scheduleGeneratorDTO.getHolidayDetailDTO();
        if (loan.getLoanRepaymentScheduleDetail().getLoanScheduleType().equals(LoanScheduleType.CUMULATIVE)) {
            // validate cumulative
            loanTransactionValidator.validateActivityNotBeforeLastTransactionDate(loan, transactionToAdjust.getTransactionDate(),
                    LoanEvent.LOAN_REPAYMENT_OR_WAIVER);
        }
        // common validations
        loanTransactionValidator.validateRepaymentDateIsOnHoliday(newTransactionDetail.getTransactionDate(),
                holidayDetailDTO.isAllowTransactionsOnHoliday(), holidayDetailDTO.getHolidays());
        loanTransactionValidator.validateRepaymentDateIsOnNonWorkingDay(newTransactionDetail.getTransactionDate(),
                holidayDetailDTO.getWorkingDays(), holidayDetailDTO.isAllowTransactionsOnNonWorkingDay());

        // installment due window: the correction keeps the N frozen on the original (the window is re-tested against
        // the new date during processing)
        newTransactionDetail.setDueWindowDays(transactionToAdjust.getDueWindowDays());
        // The reversal below drops an interest waiver's links to the installments it was applied to, so the earliest of
        // their due dates is read first: on a parking loan the parked excess is settled from that date afterwards.
        final LocalDate waivedInterestDueDate = transactionToAdjust.isWaiveInterest()
                && loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking()
                        ? transactionToAdjust.getLoanTransactionToRepaymentScheduleMappings().stream()
                                .map(mapping -> mapping.getLoanRepaymentScheduleInstallment().getDueDate()).min(LocalDate::compareTo)
                                .orElse(null)
                        : null;
        adjustExistingTransaction(loan, newTransactionDetail, transactionToAdjust, scheduleGeneratorDTO, reversalTxnExternalId);

        loanAccrualsProcessingService.reprocessExistingAccruals(loan, true);
        if (loan.isInterestBearingAndInterestRecalculationEnabled()) {
            loanAccrualsProcessingService.processIncomePostingAndAccruals(loan, true);
        }

        boolean thereIsNewTransaction = newTransactionDetail.isGreaterThanZero();
        if (thereIsNewTransaction) {
            if (paymentDetail != null) {
                this.paymentDetailWritePlatformService.persistPaymentDetail(paymentDetail);
            }
            this.loanTransactionRepository.saveAndFlush(newTransactionDetail);
            journalEntryPoster.postJournalEntriesForLoanTransaction(newTransactionDetail, false, false);
        }

        loan = saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
            Note note;
            /**
             * If a new transaction is not created, associate note with the transaction to be adjusted
             **/
            if (thereIsNewTransaction) {
                note = Note.loanTransactionNote(loan, newTransactionDetail, noteText);
            } else {
                note = Note.loanTransactionNote(loan, transactionToAdjust, noteText);
            }
            this.noteRepository.save(note);
        }

        Collection<Long> transactionIds = new ArrayList<>();
        List<LoanTransaction> transactions = loan.getLoanTransactions();
        for (LoanTransaction transaction : transactions) {
            if (transaction.isRefund() && transaction.isNotReversed()) {
                transactionIds.add(transaction.getId());
            }
        }

        if (!transactionIds.isEmpty()) {
            this.accountTransfersWritePlatformService.reverseTransfersWithFromAccountTransactions(transactionIds,
                    PortfolioAccountType.LOAN);
        }
        loanLifecycleStateMachine.determineAndTransition(loan, loan.getLastUserTransactionDate());

        loanAccrualsProcessingService.processAccrualsOnInterestRecalculation(loan, loan.isInterestBearingAndInterestRecalculationEnabled(),
                true);

        // The replacement of an adjusted repayment is a new repayment: on a parking loan the due dates it now covers
        // are swept on their dates, and a payoff moves what is still parked to overpayment, exactly as when a repayment
        // is posted. Before the delinquency tag, so the tag sees the installments those sweeps settle.
        if (thereIsNewTransaction && newTransactionDetail.isRepaymentLikeType()
                && loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking()
                && passesTheDateRulesOfANewRepayment(loan, newTransactionDetail.getTransactionDate())) {
            this.loanAccountDomainService.settleParkedExcessAfterRepayment(loan, newTransactionDetail, holidayDetailDTO);
        }

        // Undoing a waiver makes what it covered due again. On an installment already due it is settled from the parked
        // excess on that due date, as after adding a charge. Left to the nightly job it would be dated on the run date,
        // and the installment would count as paid late while the money was parked. A due date before the loan's latest
        // transaction is the exception: no sweep can be dated before that transaction, so the nightly job pays it.
        // The waiver is reversed by now, so isChargesWaiver() and isInterestWaiver() no longer hold.
        if (transactionToAdjust.isWaiveCharge() && loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking()) {
            final LocalDate chargeDueDate = transactionToAdjust.getLoanChargesPaid().stream()
                    .map(chargePaidBy -> chargePaidBy.getLoanCharge().getEffectiveDueDate()).filter(Objects::nonNull)
                    .min(LocalDate::compareTo).orElse(null);
            this.loanAccountDomainService.settleParkedExcessForDueDatesFrom(loan, chargeDueDate, false);
        }
        if (waivedInterestDueDate != null) {
            this.loanAccountDomainService.settleParkedExcessForDueDatesFrom(loan, waivedInterestDueDate, false);
        }

        // Undoing a refund of parked excess puts the money back as if it had never left. A due date that has passed
        // since the refund was swept only for what the refund had left, or not at all. It is settled now, dated on that
        // due date, and the penalties levied for it since are removed. The nightly job does that only for a due date
        // that has no sweep at all, and would pay the rest dated on its run date. Where those penalties cannot be
        // removed (an NPA loan, the penalty reconcile disabled) a past due date stays with the job. An installment
        // that a later payment has paid in the meantime is not settled again: it stays paid late, with its penalties.
        if (transactionToAdjust.isRefundFromParkedExcess()) {
            this.loanAccountDomainService.settleParkedExcessDueDatesAfterRefundUndo(loan, transactionToAdjust.getTransactionDate());
        }

        this.loanAccountDomainService.setLoanDelinquencyTag(loan, DateUtils.getBusinessLocalDate());

        LoanAdjustTransactionBusinessEvent.Data eventData = new LoanAdjustTransactionBusinessEvent.Data(transactionToAdjust);
        if (newTransactionDetail.isRepaymentLikeType() && thereIsNewTransaction) {
            eventData.setNewTransactionDetail(newTransactionDetail);
        }
        Long entityId = transactionToAdjust.getId();
        ExternalId entityExternalId = transactionToAdjust.getExternalId();

        if (thereIsNewTransaction) {
            entityId = newTransactionDetail.getId();
            entityExternalId = newTransactionDetail.getExternalId();
        }

        journalEntryPoster.postJournalEntriesForLoanTransaction(transactionToAdjust, false, false);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        businessEventNotifierService.notifyPostBusinessEvent(new LoanAdjustTransactionBusinessEvent(eventData));

        return new CommandProcessingResultBuilder() //
                .withCommandId(commandId) //
                .withEntityId(entityId) //
                .withEntityExternalId(entityExternalId) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loan.getId()) //
                .with(changes).build();
    }

    /**
     * A new repayment is checked against the client transfer date and (hold-guarantee products) the last transaction
     * date before it is saved, so the sweeps that follow it, all dated later, pass those rules too. An adjustment is
     * only checked against the date of the transaction it replaces. When the replacement's own date would not pass, a
     * sweep dated after it could be refused and take the whole adjustment with it: nothing is swept here then, and the
     * nightly job settles the loan on its run date, as it did before adjustments settled at all.
     */
    private boolean passesTheDateRulesOfANewRepayment(final Loan loan, final LocalDate transactionDate) {
        try {
            loanTransactionValidator.validateActivityNotBeforeClientOrGroupTransferDate(loan, LoanEvent.LOAN_REPAYMENT_OR_WAIVER,
                    transactionDate);
            loanTransactionValidator.validateActivityNotBeforeLastTransactionDate(loan, transactionDate,
                    LoanEvent.LOAN_REPAYMENT_OR_WAIVER);
            return true;
        } catch (AbstractPlatformDomainRuleException e) {
            log.warn(
                    "Loan [id={}]: the adjusted repayment dated {} would not pass as a new repayment ({}); nothing is swept now, the "
                            + "dues its parked excess covers stay open until the nightly job.",
                    loan.getId(), transactionDate, e.getGlobalisationMessageCode());
            return false;
        }
    }

    public void adjustExistingTransaction(final Loan loan, final LoanTransaction newTransactionDetail,
            final LoanTransaction transactionForAdjustment, final ScheduleGeneratorDTO scheduleGeneratorDTO,
            final ExternalId reversalExternalId) {
        loanTransactionValidator.validateActivityNotBeforeClientOrGroupTransferDate(loan, LoanEvent.LOAN_REPAYMENT_OR_WAIVER,
                transactionForAdjustment.getTransactionDate());

        if (!transactionForAdjustment.isAccrualRelated() && transactionForAdjustment.isNotRepaymentLikeType()
                && transactionForAdjustment.isNotWaiver() && transactionForAdjustment.isNotCreditBalanceRefund()
                && !transactionForAdjustment.isRefundForActiveLoan() && !transactionForAdjustment.isDeferredIncome()
                && !transactionForAdjustment.isCapitalizedIncomeAdjustment() && !transactionForAdjustment.isBuyDownFeeAdjustment()) {
            final String errorMessage = "Only (non-reversed) transactions of type repayment, waiver, accrual, credit balance refund, refund, capitalized income, capitalized income adjustment, buy down fee or buy down fee adjustment can be adjusted.";
            throw new InvalidLoanTransactionTypeException("transaction",
                    "adjustment.is.only.allowed.to.repayment.or.waiver.or.creditbalancerefund.or.capitalizedIncome.or.capitalizedIncomeAdjustment.or.buyDownFee.or.buyDownFeeAdjustment.transactions",
                    errorMessage);
        }

        // A repayment that parked excess can only be reversed while its parked amount is still available in the
        // loan-level pool. Once the sweeper (REPAYMENT_FROM_EXCESS_AMOUNT) has consumed it against installments,
        // reversing the funding transaction would double-spend: installments would stay paid with money that was
        // returned (the replay refuses it as an unfunded sweep). The sweep transactions must be reversed first.
        // A sweep's own parked portion (what it could not apply on a replay) is exempt: removing a sweep only ever
        // returns money to the pool, so it can never leave a later sweep unfunded.
        // A refund paid out of the parked excess is exempt for the same reason: its portion is money it took out of
        // the pool, and undoing it puts that money back. The same money may also have been refunded rather than swept,
        // so the remedy names both.
        if (loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking() && !transactionForAdjustment.isRepaymentFromExcessAmount()
                && !transactionForAdjustment.isRefundFromParkedExcess()) {
            final MonetaryCurrency loanCurrency = loan.getCurrency();
            final Money parkedByTransaction = transactionForAdjustment.getExcessPayment(loanCurrency);
            if (parkedByTransaction.isGreaterThanZero()) {
                final Money availableExcess = Money.of(loanCurrency, loan.getTotalExcessPaymentAmount());
                if (parkedByTransaction.isGreaterThan(availableExcess)) {
                    throw new InvalidLoanTransactionTypeException("transaction", "parked.excess.already.consumed",
                            "The parked excess of this transaction has already been applied to installments or refunded. Reverse the "
                                    + "later 'Repayment From Excess Amount' transaction(s) and refund(s) of parked excess first.");
                }
            }
        }
        // Undoing a refund paid out of the parked excess returns the money to the pool, which only the nightly job
        // moves on: it applies it on an active loan and reclassifies it to overpayment on a paid-off one. In any other
        // status the money would stay parked on a loan the job never settles.
        if (transactionForAdjustment.isRefundFromParkedExcess()
                && !(loan.getStatus().isActive() || loan.isClosedObligationsMet() || loan.getStatus().isOverpaid())) {
            throw new InvalidLoanTransactionTypeException("transaction", "excess.refund.undo.not.allowed.in.loan.status",
                    "A refund of parked excess can only be undone while the loan is active, closed with obligations met or overpaid.");
        }

        loanChargeValidator.validateRepaymentTypeTransactionNotBeforeAChargeRefund(transactionForAdjustment.getLoan(),
                transactionForAdjustment, "reversed");
        transactionForAdjustment.reverse(reversalExternalId);
        transactionForAdjustment.manuallyAdjustedOrReversed();

        // For NPA loans, when CHARGE_PAYMENT is reversed, create ACCRUAL_SUSPENSE to restore suspense balance
        // (since ACCRUAL_SUSPENSE_REVERSE was created when payment was made)
        if (transactionForAdjustment.getTypeOf().equals(LoanTransactionType.CHARGE_PAYMENT) && loan.isNpa()
                && loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            LoanTransaction suspenseReverseTransaction = findMatchingSuspenseReverseTransaction(loan, transactionForAdjustment);

            if (suspenseReverseTransaction != null) {
                // Reverse the ACCRUAL_SUSPENSE_REVERSE transaction
                suspenseReverseTransaction.reverse(reversalExternalId);
                suspenseReverseTransaction.manuallyAdjustedOrReversed();
                loanTransactionRepository.saveAndFlush(suspenseReverseTransaction);
                journalEntryPoster.postJournalEntriesForLoanTransaction(suspenseReverseTransaction, false, false);

                // Create ACCRUAL_SUSPENSE to restore the suspense balance
                BigDecimal interestPortion = suspenseReverseTransaction.getInterestPortion();
                BigDecimal feePortion = suspenseReverseTransaction.getFeeChargesPortion();
                BigDecimal penaltyPortion = suspenseReverseTransaction.getPenaltyChargesPortion();
                BigDecimal totalAmount = MathUtil.add(interestPortion, feePortion, penaltyPortion);

                if (MathUtil.isGreaterThanZero(totalAmount)) {
                    LoanTransaction accrualSuspenseTransaction = LoanTransaction.accrueSuspenseTransaction(loan, loan.getOffice(),
                            transactionForAdjustment.getTransactionDate(), totalAmount, interestPortion, feePortion, penaltyPortion,
                            reversalExternalId);
                    LoanTransaction savedSuspenseTransaction = loanTransactionRepository.save(accrualSuspenseTransaction);
                    loanTransactionRepository.flush(); // Flush to ensure ID is available for journal entry posting
                    loan.addLoanTransaction(savedSuspenseTransaction);
                    journalEntryPoster.postJournalEntriesForLoanTransaction(savedSuspenseTransaction, false, false);
                }
            }
        }

        if (transactionForAdjustment.getTypeOf().equals(LoanTransactionType.MERCHANT_ISSUED_REFUND)
                || transactionForAdjustment.getTypeOf().equals(LoanTransactionType.PAYOUT_REFUND)) {
            loan.getLoanTransactions().stream() //
                    .filter(LoanTransaction::isNotReversed)
                    .filter(loanTransaction -> loanTransaction.getLoanTransactionRelations().stream()
                            .anyMatch(relation -> relation.getRelationType().equals(LoanTransactionRelationTypeEnum.RELATED)
                                    && relation.getToTransaction().getId().equals(transactionForAdjustment.getId())))
                    .forEach(loanTransaction -> {
                        loanChargeValidator.validateRepaymentTypeTransactionNotBeforeAChargeRefund(loanTransaction.getLoan(),
                                loanTransaction, "reversed");
                        loanTransaction.reverse();
                        loanTransaction.manuallyAdjustedOrReversed();
                        journalEntryPoster.postJournalEntriesForLoanTransaction(loanTransaction, false, false);
                        LoanAdjustTransactionBusinessEvent.Data eventData = new LoanAdjustTransactionBusinessEvent.Data(loanTransaction);
                        businessEventNotifierService.notifyPostBusinessEvent(new LoanAdjustTransactionBusinessEvent(eventData));
                    });
        }

        if (loan.isClosedWrittenOff()) {
            // find write off transaction and reverse it
            final LoanTransaction writeOffTransaction = loan.findWriteOffTransaction();
            loanChargeValidator.validateRepaymentTypeTransactionNotBeforeAChargeRefund(writeOffTransaction.getLoan(), writeOffTransaction,
                    "reversed");
            writeOffTransaction.reverse();
        }

        if (newTransactionDetail.isRepaymentLikeType() || newTransactionDetail.isWaiver()) {
            loanDownPaymentHandlerService.handleRepaymentOrRecoveryOrWaiverTransaction(loan, newTransactionDetail, transactionForAdjustment,
                    scheduleGeneratorDTO);
        }

        // A refund is not repayment-like, so the branch above does not reprocess it. Replaying the surviving
        // transactions is what re-applies the payments the refund had un-allocated, restoring the installments it
        // reopened; the caller then recomputes the loan status from the resulting balances.
        if (transactionForAdjustment.getTypeOf().equals(LoanTransactionType.CAPITALIZED_INCOME)
                || transactionForAdjustment.getTypeOf().equals(LoanTransactionType.REFUND_FOR_ACTIVE_LOAN)) {
            reprocessLoanTransactionsService.reprocessTransactions(loan);
        }
    }

    private Loan saveAndFlushLoanWithDataIntegrityViolationChecks(final Loan loan) {
        /*
         * Due to the "saveAndFlushLoanWithDataIntegrityViolationChecks" method the loan is saved and flushed in the
         * middle of the transaction. EclipseLink is in some situations are saving inconsistently the newly created
         * associations, like the newly created repayment schedule installments. The save and flush cannot be removed
         * safely till any native queries are used as part of this transaction either. See:
         * this.loanAccountDomainService.recalculateAccruals(loan);
         */
        try {
            loanRepaymentScheduleInstallmentRepository.saveAll(loan.getRepaymentScheduleInstallments());
            return this.loanRepositoryWrapper.saveAndFlush(loan);
        } catch (final JpaSystemException | DataIntegrityViolationException e) {
            final Throwable realCause = e.getCause();
            final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
            final DataValidatorBuilder baseDataValidator = new DataValidatorBuilder(dataValidationErrors).resource("loan.transaction");
            if (LoanUniqueConstraintViolationMatcher.isDuplicateLoanTransactionExternalId(realCause)) {
                baseDataValidator.reset().parameter(LoanApiConstants.externalIdParameterName).failWithCode("value.must.be.unique");
            }
            if (!dataValidationErrors.isEmpty()) {
                throw new PlatformApiDataValidationException("validation.msg.validation.errors.exist", "Validation errors exist.",
                        dataValidationErrors, e);
            }
            throw e;
        }
    }

    /**
     * Finds the ACCRUAL_SUSPENSE_REVERSE transaction that matches a specific charge payment transaction.
     *
     * Note: ACCRUAL_SUSPENSE_REVERSE amounts are capped to available suspense balance, so they may be <= charge payment
     * amounts. Matching criteria: 1. Same transaction date 2. Reverse amounts are <= charge payment amounts (capped) 3.
     * At least one portion matches exactly (to handle cases where capping occurred) 4. If multiple matches, prefer the
     * one with the highest total amount (most specific match)
     */
    private LoanTransaction findMatchingSuspenseReverseTransaction(final Loan loan, final LoanTransaction chargePaymentTransaction) {
        BigDecimal paymentInterest = MathUtil.nullToZero(chargePaymentTransaction.getInterestPortion());
        BigDecimal paymentFee = MathUtil.nullToZero(chargePaymentTransaction.getFeeChargesPortion());
        BigDecimal paymentPenalty = MathUtil.nullToZero(chargePaymentTransaction.getPenaltyChargesPortion());

        // Early return if charge payment has no interest/fee/penalty portions
        if (paymentInterest.compareTo(BigDecimal.ZERO) == 0 && paymentFee.compareTo(BigDecimal.ZERO) == 0
                && paymentPenalty.compareTo(BigDecimal.ZERO) == 0) {
            return null;
        }

        LocalDate transactionDate = chargePaymentTransaction.getTransactionDate();

        return loan.getLoanTransactions().stream().filter(t -> t.getTypeOf().equals(LoanTransactionType.ACCRUAL_SUSPENSE_REVERSE))
                .filter(t -> t.getTransactionDate().equals(transactionDate)).filter(LoanTransaction::isNotReversed)
                .filter(t -> matchesChargePayment(t, paymentInterest, paymentFee, paymentPenalty))
                .max(Comparator.comparing(this::calculateTotalTransactionAmount)).orElse(null);
    }

    /**
     * Checks if an ACCRUAL_SUSPENSE_REVERSE transaction matches a charge payment by amounts.
     */
    private boolean matchesChargePayment(final LoanTransaction reverseTransaction, final BigDecimal paymentInterest,
            final BigDecimal paymentFee, final BigDecimal paymentPenalty) {
        BigDecimal reverseInterest = MathUtil.nullToZero(reverseTransaction.getInterestPortion());
        BigDecimal reverseFee = MathUtil.nullToZero(reverseTransaction.getFeeChargesPortion());
        BigDecimal reversePenalty = MathUtil.nullToZero(reverseTransaction.getPenaltyChargesPortion());

        // Reverse amounts must be <= charge payment amounts (due to capping)
        if (reverseInterest.compareTo(paymentInterest) > 0 || reverseFee.compareTo(paymentFee) > 0
                || reversePenalty.compareTo(paymentPenalty) > 0) {
            return false;
        }

        // At least one portion must match exactly (ensures we're matching the correct transaction)
        return (paymentInterest.compareTo(BigDecimal.ZERO) > 0 && reverseInterest.compareTo(paymentInterest) == 0)
                || (paymentFee.compareTo(BigDecimal.ZERO) > 0 && reverseFee.compareTo(paymentFee) == 0)
                || (paymentPenalty.compareTo(BigDecimal.ZERO) > 0 && reversePenalty.compareTo(paymentPenalty) == 0);
    }

    /**
     * Calculates the total amount of a transaction (interest + fee + penalty).
     */
    private BigDecimal calculateTotalTransactionAmount(final LoanTransaction transaction) {
        return MathUtil.add(MathUtil.nullToZero(transaction.getInterestPortion()), MathUtil.nullToZero(transaction.getFeeChargesPortion()),
                MathUtil.nullToZero(transaction.getPenaltyChargesPortion()));
    }
}
