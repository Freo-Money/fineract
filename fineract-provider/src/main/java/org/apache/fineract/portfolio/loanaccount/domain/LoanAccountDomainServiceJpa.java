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

import jakarta.annotation.Nullable;
import jakarta.persistence.FlushModeType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.AbstractPersistableCustom;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.persistence.FlushModeHandler;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.core.service.MathUtil;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanBalanceChangedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanChargePaymentPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanChargePaymentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanCreditBalanceRefundPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanCreditBalanceRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanForeClosurePostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanForeClosurePreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanRefundPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionDownPaymentPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionDownPaymentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionGoodwillCreditPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionGoodwillCreditPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionInterestPaymentWaiverPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionInterestPaymentWaiverPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionInterestRefundPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionInterestRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionMakeRepaymentPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionMakeRepaymentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionMerchantIssuedRefundPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionMerchantIssuedRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionPayoutRefundPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionPayoutRefundPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionRecoveryPaymentPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanTransactionRecoveryPaymentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.organisation.holiday.domain.Holiday;
import org.apache.fineract.organisation.holiday.domain.HolidayRepository;
import org.apache.fineract.organisation.holiday.domain.HolidayStatusType;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.workingdays.domain.WorkingDays;
import org.apache.fineract.organisation.workingdays.domain.WorkingDaysRepositoryWrapper;
import org.apache.fineract.portfolio.account.domain.AccountTransferStandingInstruction;
import org.apache.fineract.portfolio.account.domain.StandingInstructionRepository;
import org.apache.fineract.portfolio.account.domain.StandingInstructionStatus;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.exception.ClientNotActiveException;
import org.apache.fineract.portfolio.collateralmanagement.domain.ClientCollateralManagement;
import org.apache.fineract.portfolio.delinquency.domain.LoanDelinquencyAction;
import org.apache.fineract.portfolio.delinquency.helper.DelinquencyEffectivePauseHelper;
import org.apache.fineract.portfolio.delinquency.service.DelinquencyReadPlatformService;
import org.apache.fineract.portfolio.delinquency.service.DelinquencyWritePlatformService;
import org.apache.fineract.portfolio.delinquency.validator.LoanDelinquencyActionData;
import org.apache.fineract.portfolio.group.domain.Group;
import org.apache.fineract.portfolio.group.exception.GroupNotActiveException;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.data.LoanChargePaidByData;
import org.apache.fineract.portfolio.loanaccount.data.LoanRefundRequestData;
import org.apache.fineract.portfolio.loanaccount.data.LoanScheduleDelinquencyData;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.data.TransactionMetaData;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.MoneyHolder;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.TransactionCtx;
import org.apache.fineract.portfolio.loanaccount.helper.ForeclosureChargeHelper;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.LoanScheduleHistoryWritePlatformService;
import org.apache.fineract.portfolio.loanaccount.rescheduleloan.domain.LoanRescheduleRequest;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanChargeValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanDownPaymentTransactionValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanForeclosureValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanTransactionValidator;
import org.apache.fineract.portfolio.loanaccount.service.InterestRefundService;
import org.apache.fineract.portfolio.loanaccount.service.InterestRefundServiceDelegate;
import org.apache.fineract.portfolio.loanaccount.service.LoanAccrualsProcessingService;
import org.apache.fineract.portfolio.loanaccount.service.LoanAssembler;
import org.apache.fineract.portfolio.loanaccount.service.LoanBalanceService;
import org.apache.fineract.portfolio.loanaccount.service.LoanChargeService;
import org.apache.fineract.portfolio.loanaccount.service.LoanDownPaymentHandlerService;
import org.apache.fineract.portfolio.loanaccount.service.LoanJournalEntryPoster;
import org.apache.fineract.portfolio.loanaccount.service.LoanOverduePenaltyPreTransactionEventService;
import org.apache.fineract.portfolio.loanaccount.service.LoanRefundService;
import org.apache.fineract.portfolio.loanaccount.service.LoanScheduleService;
import org.apache.fineract.portfolio.loanaccount.service.LoanTransactionProcessingService;
import org.apache.fineract.portfolio.loanaccount.service.LoanTransactionService;
import org.apache.fineract.portfolio.loanaccount.service.LoanUtilService;
import org.apache.fineract.portfolio.loanaccount.service.ReprocessLoanTransactionsService;
import org.apache.fineract.portfolio.loanproduct.domain.LoanSupportedInterestRefundTypes;
import org.apache.fineract.portfolio.note.domain.Note;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetail;
import org.apache.fineract.portfolio.repaymentwithpostdatedchecks.data.PostDatedChecksStatus;
import org.apache.fineract.portfolio.repaymentwithpostdatedchecks.domain.PostDatedChecks;
import org.apache.fineract.portfolio.repaymentwithpostdatedchecks.domain.PostDatedChecksRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class LoanAccountDomainServiceJpa implements LoanAccountDomainService {

    private final LoanAssembler loanAccountAssembler;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanTransactionRepository loanTransactionRepository;
    private final ConfigurationDomainService configurationDomainService;
    private final HolidayRepository holidayRepository;
    private final WorkingDaysRepositoryWrapper workingDaysRepository;
    private final NoteRepository noteRepository;
    private final BusinessEventNotifierService businessEventNotifierService;
    private final LoanUtilService loanUtilService;
    private final StandingInstructionRepository standingInstructionRepository;
    private final PostDatedChecksRepository postDatedChecksRepository;
    private final LoanCollateralManagementRepository loanCollateralManagementRepository;
    private final DelinquencyWritePlatformService delinquencyWritePlatformService;
    private final LoanLifecycleStateMachine loanLifecycleStateMachine;
    private final ExternalIdFactory externalIdFactory;
    private final FlushModeHandler flushModeHandler;
    private final DelinquencyEffectivePauseHelper delinquencyEffectivePauseHelper;
    private final DelinquencyReadPlatformService delinquencyReadPlatformService;
    private final LoanAccrualsProcessingService loanAccrualsProcessingService;
    private final InterestRefundServiceDelegate interestRefundServiceDelegate;
    private final LoanTransactionValidator loanTransactionValidator;
    private final LoanForeclosureValidator loanForeclosureValidator;
    private final LoanDownPaymentTransactionValidator loanDownPaymentTransactionValidator;
    private final LoanChargeService loanChargeService;
    private final LoanScheduleService loanScheduleService;
    private final LoanDownPaymentHandlerService loanDownPaymentHandlerService;
    private final LoanChargeValidator loanChargeValidator;
    private final LoanRefundService loanRefundService;
    private final LoanAccountService loanAccountService;
    private final ReprocessLoanTransactionsService reprocessLoanTransactionsService;
    private final LoanTransactionProcessingService loanTransactionProcessingService;
    private final LoanBalanceService loanBalanceService;
    private final LoanTransactionService loanTransactionService;
    private final LoanAccountDomainServiceJpaHelper loanAccountDomainServiceJpaHelper;
    private final LoanJournalEntryPoster journalEntryPoster;
    private final LoanScheduleHistoryWritePlatformService loanScheduleHistoryWritePlatformService;
    private final ForeclosureChargeHelper foreclosureChargeHelper;
    // Resolved lazily: the penalty service depends (through the charge service) on this service.
    private final ObjectProvider<LoanOverduePenaltyPreTransactionEventService> overduePenaltyEventServiceProvider;

    @Transactional
    @Override
    public LoanTransaction makeRepayment(final LoanTransactionType repaymentTransactionType, final Loan loan,
            final LocalDate transactionDate, final BigDecimal transactionAmount, final PaymentDetail paymentDetail, final String noteText,
            final ExternalId txnExternalId, final boolean isRecoveryRepayment, final String chargeRefundChargeType,
            boolean isAccountTransfer, HolidayDetailDTO holidayDetailDto, Boolean isHolidayValidationDone) {
        return makeRepayment(repaymentTransactionType, loan, transactionDate, transactionAmount, paymentDetail, noteText, txnExternalId,
                isRecoveryRepayment, chargeRefundChargeType, isAccountTransfer, holidayDetailDto, isHolidayValidationDone, false);
    }

    @Transactional
    @Override
    public void updateLoanCollateralStatus(Set<LoanCollateralManagement> loanCollateralManagementSet, boolean isReleased) {
        for (LoanCollateralManagement loanCollateralManagement : loanCollateralManagementSet) {
            loanCollateralManagement.setIsReleased(isReleased);
        }
        this.loanCollateralManagementRepository.saveAll(loanCollateralManagementSet);
    }

    @Nullable
    private LoanTransaction createInterestRefundLoanTransaction(Loan loan, LoanTransaction refundTransaction) {

        InterestRefundService interestRefundService = interestRefundServiceDelegate.lookupInterestRefundService(loan);
        if (interestRefundService == null) {
            return null;
        }

        Money totalInterest = interestRefundService.totalInterestByTransactions(null, loan.getId(), refundTransaction.getTransactionDate(),
                List.of(), loan.getLoanTransactions().stream().map(AbstractPersistableCustom::getId).toList());
        Money newTotalInterest = interestRefundService.totalInterestByTransactions(null, loan.getId(),
                refundTransaction.getTransactionDate(), List.of(refundTransaction),
                loan.getLoanTransactions().stream().map(AbstractPersistableCustom::getId).toList());
        BigDecimal interestRefundAmount = totalInterest.minus(newTotalInterest).getAmount();

        if (MathUtil.isZero(interestRefundAmount)) {
            return null;
        }
        final ExternalId txnExternalId = externalIdFactory.create();
        businessEventNotifierService.notifyPreBusinessEvent(new LoanTransactionInterestRefundPreBusinessEvent(loan));
        return LoanTransaction.interestRefund(loan, interestRefundAmount, refundTransaction.getDateOf(), txnExternalId);
    }

    @Override
    public LoanTransaction createManualInterestRefundWithAmount(final Loan loan, final LoanTransaction targetTransaction,
            final BigDecimal interestRefundAmount, final PaymentDetail paymentDetail, final ExternalId txnExternalId) {
        businessEventNotifierService.notifyPreBusinessEvent(new LoanTransactionInterestRefundPreBusinessEvent(loan));
        return LoanTransaction.interestRefund(loan, interestRefundAmount, targetTransaction.getDateOf(), paymentDetail, txnExternalId);
    }

    @Transactional
    @Override
    public LoanTransaction makeRepayment(final LoanTransactionType repaymentTransactionType, Loan loan, final LocalDate transactionDate,
            final BigDecimal transactionAmount, final PaymentDetail paymentDetail, final String noteText, final ExternalId txnExternalId,
            final boolean isRecoveryRepayment, final String chargeRefundChargeType, boolean isAccountTransfer,
            HolidayDetailDTO holidayDetailDto, Boolean isHolidayValidationDone, final boolean isLoanToLoanTransfer) {
        checkClientOrGroupActive(loan);
        loanTransactionValidator.validateTransactionDateNotBeforeLastUserTransactionDate(loan, transactionDate, null);

        LoanBusinessEvent repaymentEvent = getLoanRepaymentTypeBusinessEvent(repaymentTransactionType, isRecoveryRepayment, loan,
                transactionDate);
        businessEventNotifierService.notifyPreBusinessEvent(repaymentEvent);

        // TODO: Is it required to validate transaction date with meeting dates
        // if repayments is synced with meeting?
        /*
         * if(loan.isSyncDisbursementWithMeeting()){ // validate actual disbursement date against meeting date
         * CalendarInstance calendarInstance = this.calendarInstanceRepository.findCalendarInstaneByLoanId
         * (loan.getId(), CalendarEntityType.LOANS.getValue()); this.loanEventApiJsonValidator
         * .validateRepaymentDateWithMeetingDate(transactionDate, calendarInstance); }
         */

        final Money repaymentAmount = Money.of(loan.getCurrency(), transactionAmount);
        LoanTransaction newRepaymentTransaction;
        if (isRecoveryRepayment) {
            newRepaymentTransaction = LoanTransaction.recoveryRepayment(loan.getOffice(), repaymentAmount, paymentDetail, transactionDate,
                    txnExternalId);
        } else {
            newRepaymentTransaction = LoanTransaction.repaymentType(repaymentTransactionType, loan.getOffice(), repaymentAmount,
                    paymentDetail, transactionDate, txnExternalId, chargeRefundChargeType);
            if (LoanTransactionType.REPAYMENT.equals(repaymentTransactionType)) {
                // installment due window: N frozen here, at posting; replays use the stored value, never the config
                newRepaymentTransaction.setDueWindowDays(InstallmentDueWindow.daysToStamp(loan,
                        loanTransactionProcessingService.getTransactionProcessor(loan.getTransactionProcessingStrategyCode()),
                        configurationDomainService.retrieveInstallmentDueWindowDays()));
            }
        }

        LocalDate recalculateFrom = null;
        if (loan.isInterestBearingAndInterestRecalculationEnabled()) {
            recalculateFrom = transactionDate;
        }
        final ScheduleGeneratorDTO scheduleGeneratorDTOForPrepay = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom,
                transactionDate, holidayDetailDto);

        LocalDate recalculateTill = loanAccountDomainServiceJpaHelper.calculateRecalculateTillDate(loan, transactionDate,
                scheduleGeneratorDTOForPrepay, repaymentAmount);

        final ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom,
                recalculateTill, holidayDetailDto);

        if (!isHolidayValidationDone) {
            final HolidayDetailDTO holidayDetailDTO = scheduleGeneratorDTO.getHolidayDetailDTO();
            loanTransactionValidator.validateRepaymentDateIsOnHoliday(newRepaymentTransaction.getTransactionDate(),
                    holidayDetailDTO.isAllowTransactionsOnHoliday(), holidayDetailDTO.getHolidays());
            loanTransactionValidator.validateRepaymentDateIsOnNonWorkingDay(newRepaymentTransaction.getTransactionDate(),
                    holidayDetailDTO.getWorkingDays(), holidayDetailDTO.isAllowTransactionsOnNonWorkingDay());
        }
        final LoanEvent event = isRecoveryRepayment ? LoanEvent.LOAN_RECOVERY_PAYMENT : LoanEvent.LOAN_REPAYMENT_OR_WAIVER;
        loanTransactionValidator.validateActivityNotBeforeLastTransactionDate(loan, newRepaymentTransaction.getTransactionDate(), event);
        loanDownPaymentTransactionValidator.validateRepaymentTypeAccountStatus(loan, newRepaymentTransaction, event);
        loanTransactionValidator.validateActivityNotBeforeClientOrGroupTransferDate(loan, event,
                newRepaymentTransaction.getTransactionDate());
        makeRepayment(loan, newRepaymentTransaction, scheduleGeneratorDTO);

        // For NPA loans, create ACCRUAL_SUSPENSE_REVERSE transactions for interest/fee/penalty portions paid
        if (loan.isNpa() && loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            LoanTransaction suspenseReverseTransaction = createAccrualSuspenseReverseForRepayment(loan, newRepaymentTransaction);
            if (suspenseReverseTransaction != null) {
                loanTransactionValidator.validateAccrualSuspenseReverseForRepayment(loan, suspenseReverseTransaction,
                        newRepaymentTransaction);
            }
        }

        if (loan.isInterestBearingAndInterestRecalculationEnabled()) {
            loanAccrualsProcessingService.reprocessExistingAccruals(loan, true);
            loanAccrualsProcessingService.processIncomePostingAndAccruals(loan, true);
        }

        loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(newRepaymentTransaction);
        loan = loanAccountService.saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        if (StringUtils.isNotBlank(noteText)) {
            final Note note = Note.loanTransactionNote(loan, newRepaymentTransaction, noteText);
            this.noteRepository.save(note);
        }

        loanAccrualsProcessingService.processAccrualsOnInterestRecalculation(loan, loan.isInterestBearingAndInterestRecalculationEnabled(),
                true);

        setLoanDelinquencyTag(loan, transactionDate);

        journalEntryPoster.postJournalEntriesForLoanTransaction(newRepaymentTransaction, isAccountTransfer, isLoanToLoanTransfer);
        if (!repaymentTransactionType.isChargeRefund()) {
            final LoanTransactionBusinessEvent transactionRepaymentEvent = getTransactionRepaymentTypeBusinessEvent(
                    repaymentTransactionType, isRecoveryRepayment, newRepaymentTransaction);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
            businessEventNotifierService.notifyPostBusinessEvent(transactionRepaymentEvent);
        }

        // disable all active standing orders linked to this loan if status
        // changes to closed
        disableStandingInstructionsLinkedToClosedLoan(loan);

        settleParkedExcessAfterRepayment(loan, newRepaymentTransaction, holidayDetailDto);

        if (loan.getLoanType().isIndividualAccount()) {
            // Mark Post Dated Check as paid.
            final Set<LoanTransactionToRepaymentScheduleMapping> loanTransactionToRepaymentScheduleMappings = newRepaymentTransaction
                    .getLoanTransactionToRepaymentScheduleMappings();

            if (loanTransactionToRepaymentScheduleMappings != null) {
                for (LoanTransactionToRepaymentScheduleMapping loanTransactionToRepaymentScheduleMapping : loanTransactionToRepaymentScheduleMappings) {
                    LoanRepaymentScheduleInstallment loanRepaymentScheduleInstallment = loanTransactionToRepaymentScheduleMapping
                            .getLoanRepaymentScheduleInstallment();
                    if (loanRepaymentScheduleInstallment != null) {
                        final boolean isPaid = loanRepaymentScheduleInstallment.isNotFullyPaidOff();
                        PostDatedChecks postDatedChecks = this.postDatedChecksRepository
                                .getPendingPostDatedCheck(loanRepaymentScheduleInstallment);

                        if (postDatedChecks != null) {
                            if (!isPaid) {
                                postDatedChecks.setStatus(PostDatedChecksStatus.POST_DATED_CHECKS_PAID);
                            } else {
                                postDatedChecks.setStatus(PostDatedChecksStatus.POST_DATED_CHECKS_PENDING);
                            }
                            this.postDatedChecksRepository.saveAndFlush(postDatedChecks);
                        } else {
                            break;
                        }
                    }
                }
            }
        }

        return newRepaymentTransaction;
    }

    private LoanBusinessEvent getLoanRepaymentTypeBusinessEvent(LoanTransactionType repaymentTransactionType, boolean isRecoveryRepayment,
            Loan loan, LocalDate transactionDate) {
        LoanBusinessEvent repaymentEvent = null;
        if (repaymentTransactionType.isRepaymentFromExcessAmount()) {
            repaymentEvent = new LoanTransactionMakeRepaymentPreBusinessEvent(loan, transactionDate, true);
        } else if (repaymentTransactionType.isRepayment()) {
            repaymentEvent = new LoanTransactionMakeRepaymentPreBusinessEvent(loan, transactionDate);
        } else if (repaymentTransactionType.isMerchantIssuedRefund()) {
            repaymentEvent = new LoanTransactionMerchantIssuedRefundPreBusinessEvent(loan);
        } else if (repaymentTransactionType.isPayoutRefund()) {
            repaymentEvent = new LoanTransactionPayoutRefundPreBusinessEvent(loan);
        } else if (repaymentTransactionType.isGoodwillCredit()) {
            repaymentEvent = new LoanTransactionGoodwillCreditPreBusinessEvent(loan);
        } else if (repaymentTransactionType.isInterestPaymentWaiver()) {
            repaymentEvent = new LoanTransactionInterestPaymentWaiverPreBusinessEvent(loan);
        } else if (repaymentTransactionType.isChargeRefund()) {
            repaymentEvent = new LoanChargePaymentPreBusinessEvent(loan, transactionDate);
        } else if (isRecoveryRepayment) {
            repaymentEvent = new LoanTransactionRecoveryPaymentPreBusinessEvent(loan);
        } else if (repaymentTransactionType.isDownPayment()) {
            repaymentEvent = new LoanTransactionDownPaymentPreBusinessEvent(loan);
        } else if (repaymentTransactionType.isInterestRefund()) {
            repaymentEvent = new LoanTransactionInterestRefundPreBusinessEvent(loan);
        }
        return repaymentEvent;
    }

    private LoanTransactionBusinessEvent getTransactionRepaymentTypeBusinessEvent(LoanTransactionType repaymentTransactionType,
            boolean isRecoveryRepayment, LoanTransaction transaction) {
        LoanTransactionBusinessEvent repaymentEvent = null;
        if (repaymentTransactionType.isRepaymentFromExcessAmount()) {
            repaymentEvent = new LoanTransactionMakeRepaymentPostBusinessEvent(transaction);
        } else if (repaymentTransactionType.isRepayment()) {
            repaymentEvent = new LoanTransactionMakeRepaymentPostBusinessEvent(transaction);
        } else if (repaymentTransactionType.isMerchantIssuedRefund()) {
            repaymentEvent = new LoanTransactionMerchantIssuedRefundPostBusinessEvent(transaction);
        } else if (repaymentTransactionType.isPayoutRefund()) {
            repaymentEvent = new LoanTransactionPayoutRefundPostBusinessEvent(transaction);
        } else if (repaymentTransactionType.isGoodwillCredit()) {
            repaymentEvent = new LoanTransactionGoodwillCreditPostBusinessEvent(transaction);
        } else if (repaymentTransactionType.isInterestPaymentWaiver()) {
            repaymentEvent = new LoanTransactionInterestPaymentWaiverPostBusinessEvent(transaction);
        } else if (repaymentTransactionType.isChargeRefund()) {
            repaymentEvent = new LoanChargePaymentPostBusinessEvent(transaction);
        } else if (isRecoveryRepayment) {
            repaymentEvent = new LoanTransactionRecoveryPaymentPostBusinessEvent(transaction);
        } else if (repaymentTransactionType.isDownPayment()) {
            repaymentEvent = new LoanTransactionDownPaymentPostBusinessEvent(transaction);
        } else if (repaymentTransactionType.isInterestRefund()) {
            repaymentEvent = new LoanTransactionInterestRefundPostBusinessEvent(transaction);
        }
        return repaymentEvent;
    }

    @Override
    @Transactional
    public LoanTransaction makeChargePayment(final Loan loan, final Long chargeId, final LocalDate transactionDate,
            final BigDecimal transactionAmount, final PaymentDetail paymentDetail, final String noteText, final ExternalId txnExternalId,
            final Integer transactionType, Integer installmentNumber, boolean isAccountTransfer) {
        checkClientOrGroupActive(loan);
        loanTransactionValidator.validateTransactionDateNotBeforeLastUserTransactionDate(loan, transactionDate, null);
        if (loan.isChargedOff() && DateUtils.isBefore(transactionDate, loan.getChargedOffOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.earlier.than.charge.off.date", "Loan: "
                    + loan.getId()
                    + " backdated transaction is not allowed. Transaction date cannot be earlier than the charge-off date of the loan",
                    loan.getId());
        }
        businessEventNotifierService.notifyPreBusinessEvent(new LoanChargePaymentPreBusinessEvent(loan, transactionDate));

        final Money paymentAmout = Money.of(loan.getCurrency(), transactionAmount);
        final LoanTransactionType loanTransactionType = LoanTransactionType.fromInt(transactionType);

        final LoanTransaction newPaymentTransaction = LoanTransaction.loanPayment(null, loan.getOffice(), paymentAmout, paymentDetail,
                transactionDate, txnExternalId, loanTransactionType);

        if (loanTransactionType.isRepaymentAtDisbursement()) {
            handlePayDisbursementTransaction(loan, chargeId, newPaymentTransaction);
        } else {
            final boolean allowTransactionsOnHoliday = this.configurationDomainService.allowTransactionsOnHolidayEnabled();
            final List<Holiday> holidays = this.holidayRepository.findByOfficeIdAndGreaterThanDate(loan.getOfficeId(), transactionDate,
                    HolidayStatusType.ACTIVE.getValue());
            final WorkingDays workingDays = this.workingDaysRepository.findOne();
            final boolean allowTransactionsOnNonWorkingDay = this.configurationDomainService.allowTransactionsOnNonWorkingDayEnabled();
            final boolean isHolidayEnabled = this.configurationDomainService.isRescheduleRepaymentsOnHolidaysEnabled();
            HolidayDetailDTO holidayDetailDTO = new HolidayDetailDTO(isHolidayEnabled, holidays, workingDays, allowTransactionsOnHoliday,
                    allowTransactionsOnNonWorkingDay);

            loanDownPaymentTransactionValidator.validateAccountStatus(loan, LoanEvent.LOAN_CHARGE_PAYMENT);
            loanTransactionValidator.validateRepaymentDateIsOnHoliday(newPaymentTransaction.getTransactionDate(),
                    holidayDetailDTO.isAllowTransactionsOnHoliday(), holidayDetailDTO.getHolidays());
            loanTransactionValidator.validateRepaymentDateIsOnNonWorkingDay(newPaymentTransaction.getTransactionDate(),
                    holidayDetailDTO.getWorkingDays(), holidayDetailDTO.isAllowTransactionsOnNonWorkingDay());
            loanTransactionValidator.validateActivityNotBeforeLastTransactionDate(loan, newPaymentTransaction.getTransactionDate(),
                    LoanEvent.LOAN_CHARGE_PAYMENT);
            loanTransactionValidator.validateActivityNotBeforeClientOrGroupTransferDate(loan, LoanEvent.LOAN_CHARGE_PAYMENT,
                    newPaymentTransaction.getTransactionDate());
            loanChargeService.makeChargePayment(loan, chargeId, newPaymentTransaction, installmentNumber);
        }
        loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(newPaymentTransaction);
        loanAccountService.saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        if (StringUtils.isNotBlank(noteText)) {
            final Note note = Note.loanTransactionNote(loan, newPaymentTransaction, noteText);
            this.noteRepository.save(note);
        }

        loanAccrualsProcessingService.processAccrualsOnInterestRecalculation(loan, loan.isInterestBearingAndInterestRecalculationEnabled(),
                true);

        // For NPA loans, create ACCRUAL_SUSPENSE_REVERSE transactions for fee/penalty portions paid in charge payment
        if (loan.isNpa() && loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            LoanTransaction suspenseReverseTransaction = createAccrualSuspenseReverseForRepayment(loan, newPaymentTransaction);
            if (suspenseReverseTransaction != null) {
                loanTransactionValidator.validateAccrualSuspenseReverseForRepayment(loan, suspenseReverseTransaction,
                        newPaymentTransaction);
            }
        }

        journalEntryPoster.postJournalEntriesForLoanTransaction(newPaymentTransaction, isAccountTransfer, false);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        businessEventNotifierService.notifyPostBusinessEvent(new LoanChargePaymentPostBusinessEvent(newPaymentTransaction));
        return newPaymentTransaction;
    }

    @Override
    @Transactional
    public LoanTransaction makeMultiChargePayment(final Loan loan, final List<LoanChargePaidByData> allocations,
            final LocalDate transactionDate, final BigDecimal totalTransactionAmount, final PaymentDetail paymentDetail,
            final String noteText, final ExternalId txnExternalId, boolean isAccountTransfer) {
        checkClientOrGroupActive(loan);
        loanTransactionValidator.validateTransactionDateNotBeforeLastUserTransactionDate(loan, transactionDate, null);
        if (loan.isChargedOff() && DateUtils.isBefore(transactionDate, loan.getChargedOffOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.earlier.than.charge.off.date", "Loan: "
                    + loan.getId()
                    + " backdated transaction is not allowed. Transaction date cannot be earlier than the charge-off date of the loan",
                    loan.getId());
        }
        // The LoanChargePaymentPreBusinessEvent (which reconciles overdue penalties) is fired by the caller
        // (payByChargeId) BEFORE the allocations are built, so the allocations reflect any newly-applied penalty.

        final Money paymentAmount = Money.of(loan.getCurrency(), totalTransactionAmount);
        final LoanTransaction newPaymentTransaction = LoanTransaction.loanPayment(null, loan.getOffice(), paymentAmount, paymentDetail,
                transactionDate, txnExternalId, LoanTransactionType.CHARGE_PAYMENT);

        final boolean allowTransactionsOnHoliday = this.configurationDomainService.allowTransactionsOnHolidayEnabled();
        final List<Holiday> holidays = this.holidayRepository.findByOfficeIdAndGreaterThanDate(loan.getOfficeId(), transactionDate,
                HolidayStatusType.ACTIVE.getValue());
        final WorkingDays workingDays = this.workingDaysRepository.findOne();
        final boolean allowTransactionsOnNonWorkingDay = this.configurationDomainService.allowTransactionsOnNonWorkingDayEnabled();
        final boolean isHolidayEnabled = this.configurationDomainService.isRescheduleRepaymentsOnHolidaysEnabled();
        HolidayDetailDTO holidayDetailDTO = new HolidayDetailDTO(isHolidayEnabled, holidays, workingDays, allowTransactionsOnHoliday,
                allowTransactionsOnNonWorkingDay);

        loanDownPaymentTransactionValidator.validateAccountStatus(loan, LoanEvent.LOAN_CHARGE_PAYMENT);
        loanTransactionValidator.validateRepaymentDateIsOnHoliday(newPaymentTransaction.getTransactionDate(),
                holidayDetailDTO.isAllowTransactionsOnHoliday(), holidayDetailDTO.getHolidays());
        loanTransactionValidator.validateRepaymentDateIsOnNonWorkingDay(newPaymentTransaction.getTransactionDate(),
                holidayDetailDTO.getWorkingDays(), holidayDetailDTO.isAllowTransactionsOnNonWorkingDay());
        loanTransactionValidator.validateActivityNotBeforeLastTransactionDate(loan, newPaymentTransaction.getTransactionDate(),
                LoanEvent.LOAN_CHARGE_PAYMENT);
        loanTransactionValidator.validateActivityNotBeforeClientOrGroupTransferDate(loan, LoanEvent.LOAN_CHARGE_PAYMENT,
                newPaymentTransaction.getTransactionDate());

        loanChargeService.makeMultiChargePayment(loan, newPaymentTransaction, allocations);

        loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(newPaymentTransaction);
        loanAccountService.saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        if (StringUtils.isNotBlank(noteText)) {
            final Note note = Note.loanTransactionNote(loan, newPaymentTransaction, noteText);
            this.noteRepository.save(note);
        }

        loanAccrualsProcessingService.processAccrualsOnInterestRecalculation(loan, loan.isInterestBearingAndInterestRecalculationEnabled(),
                true);

        if (loan.isNpa() && loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            LoanTransaction suspenseReverseTransaction = createAccrualSuspenseReverseForRepayment(loan, newPaymentTransaction);
            if (suspenseReverseTransaction != null) {
                loanTransactionValidator.validateAccrualSuspenseReverseForRepayment(loan, suspenseReverseTransaction,
                        newPaymentTransaction);
            }
        }

        journalEntryPoster.postJournalEntriesForLoanTransaction(newPaymentTransaction, isAccountTransfer, false);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        businessEventNotifierService.notifyPostBusinessEvent(new LoanChargePaymentPostBusinessEvent(newPaymentTransaction));
        return newPaymentTransaction;
    }

    private void handlePayDisbursementTransaction(final Loan loan, final Long chargeId, final LoanTransaction chargesPayment) {
        LoanCharge charge = null;
        for (final LoanCharge loanCharge : loan.getCharges()) {
            if (loanCharge.isActive() && chargeId.equals(loanCharge.getId())) {
                charge = loanCharge;
            }
        }
        final LoanChargePaidBy loanChargePaidBy = new LoanChargePaidBy(chargesPayment, charge, charge.amount(), null,
                configurationDomainService.getTaxRoundingMode());
        chargesPayment.getLoanChargesPaid().add(loanChargePaidBy);
        final Money zero = Money.zero(loan.getCurrency());
        chargesPayment.updateComponents(zero, zero, charge.getAmount(loan.getCurrency()), zero);
        chargesPayment.updateLoan(loan);
        loan.addLoanTransaction(chargesPayment);
        loanBalanceService.updateLoanOutstandingBalances(loan);
        charge.markAsFullyPaid();
    }

    private void checkClientOrGroupActive(final Loan loan) {
        final Client client = loan.client();
        if (client != null) {
            if (client.isNotActive()) {
                throw new ClientNotActiveException(client.getId());
            }
        }
        final Group group = loan.group();
        if (group != null) {
            if (group.isNotActive()) {
                throw new GroupNotActiveException(group.getId());
            }
        }
    }

    @Override
    public LoanTransaction makeRefund(final Long accountId, final CommandProcessingResultBuilder builderResult,
            final LocalDate transactionDate, final BigDecimal transactionAmount, final PaymentDetail paymentDetail, final String noteText,
            final ExternalId txnExternalId) {
        final Loan loan = this.loanAccountAssembler.assembleFrom(accountId);
        checkClientOrGroupActive(loan);
        loanTransactionValidator.validateTransactionDateNotBeforeLastUserTransactionDate(loan, transactionDate, null);
        if (loan.isChargedOff() && DateUtils.isBefore(transactionDate, loan.getChargedOffOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.earlier.than.charge.off.date", "Loan: "
                    + loan.getId()
                    + " backdated transaction is not allowed. Transaction date cannot be earlier than the charge-off date of the loan",
                    loan.getId());
        }
        businessEventNotifierService.notifyPreBusinessEvent(new LoanRefundPreBusinessEvent(loan));

        final Money refundAmount = Money.of(loan.getCurrency(), transactionAmount);
        final LoanTransaction newRefundTransaction = LoanTransaction.refund(loan.getOffice(), refundAmount, paymentDetail, transactionDate,
                txnExternalId);
        final boolean allowTransactionsOnHoliday = this.configurationDomainService.allowTransactionsOnHolidayEnabled();
        final List<Holiday> holidays = this.holidayRepository.findByOfficeIdAndGreaterThanDate(loan.getOfficeId(), transactionDate,
                HolidayStatusType.ACTIVE.getValue());
        final WorkingDays workingDays = this.workingDaysRepository.findOne();
        final boolean allowTransactionsOnNonWorkingDay = this.configurationDomainService.allowTransactionsOnNonWorkingDayEnabled();

        loanTransactionValidator.validateRepaymentDateIsOnHoliday(newRefundTransaction.getTransactionDate(), allowTransactionsOnHoliday,
                holidays);
        loanTransactionValidator.validateRepaymentDateIsOnNonWorkingDay(newRefundTransaction.getTransactionDate(), workingDays,
                allowTransactionsOnNonWorkingDay);

        loanRefundService.makeRefund(loan, newRefundTransaction);

        loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(newRefundTransaction);
        this.loanRepositoryWrapper.saveAndFlush(loan);

        if (StringUtils.isNotBlank(noteText)) {
            final Note note = Note.loanTransactionNote(loan, newRefundTransaction, noteText);
            this.noteRepository.save(note);
        }

        journalEntryPoster.postJournalEntriesForLoanTransaction(newRefundTransaction, true, false);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        businessEventNotifierService.notifyPostBusinessEvent(new LoanRefundPostBusinessEvent(newRefundTransaction));
        builderResult.withEntityId(newRefundTransaction.getId()).withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId())
                .withGroupId(loan.getGroupId());

        return newRefundTransaction;
    }

    @Transactional
    @Override
    public LoanTransaction makeDisburseTransaction(final Long loanId, final LocalDate transactionDate, final BigDecimal transactionAmount,
            final PaymentDetail paymentDetail, final String noteText, final ExternalId txnExternalId) {
        return makeDisburseTransaction(loanId, transactionDate, transactionAmount, paymentDetail, noteText, txnExternalId, false);
    }

    @Transactional
    @Override
    public LoanTransaction makeDisburseTransaction(final Long loanId, final LocalDate transactionDate, final BigDecimal transactionAmount,
            final PaymentDetail paymentDetail, final String noteText, final ExternalId txnExternalId, final boolean isLoanToLoanTransfer) {
        final Loan loan = this.loanAccountAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        if (loan.isChargedOff() && DateUtils.isBefore(transactionDate, loan.getChargedOffOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.earlier.than.charge.off.date", "Loan: "
                    + loan.getId()
                    + " backdated transaction is not allowed. Transaction date cannot be earlier than the charge-off date of the loan",
                    loan.getId());
        }
        final Money amount = Money.of(loan.getCurrency(), transactionAmount);
        LoanTransaction disbursementTransaction = LoanTransaction.disbursement(loan, amount, paymentDetail, transactionDate, txnExternalId,
                loan.getTotalOverpaidAsMoney());

        // Subtract Previous loan outstanding balance from netDisbursalAmount
        loan.deductFromNetDisbursalAmount(transactionAmount);

        disbursementTransaction.updateLoan(loan);
        loan.addLoanTransaction(disbursementTransaction);
        loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(disbursementTransaction);
        loanAccountService.saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        if (StringUtils.isNotBlank(noteText)) {
            final Note note = Note.loanTransactionNote(loan, disbursementTransaction, noteText);
            this.noteRepository.save(note);
        }

        journalEntryPoster.postJournalEntriesForLoanTransaction(disbursementTransaction, true, isLoanToLoanTransfer);
        return disbursementTransaction;
    }

    @Override
    public void reverseTransfer(final LoanTransaction loanTransaction) {
        if (loanTransaction.getLoan().isChargedOff()
                && DateUtils.isBefore(loanTransaction.getTransactionDate(), loanTransaction.getLoan().getChargedOffOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.earlier.than.charge.off.date",
                    "Loan transaction: " + loanTransaction.getId()
                            + " reversal is not allowed before or on the date when the loan got charged-off",
                    loanTransaction.getId());
        }
        loanChargeValidator.validateRepaymentTypeTransactionNotBeforeAChargeRefund(loanTransaction.getLoan(), loanTransaction, "reversed");
        loanTransaction.reverse();
        loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(loanTransaction);
    }

    @Override
    public void setLoanDelinquencyTag(final Loan loan, final LocalDate transactionDate) {
        LoanScheduleDelinquencyData loanDelinquencyData = new LoanScheduleDelinquencyData(loan.getId(), transactionDate, null, loan);
        final List<LoanDelinquencyAction> savedDelinquencyList = delinquencyReadPlatformService
                .retrieveLoanDelinquencyActions(loan.getId());
        List<LoanDelinquencyActionData> effectiveDelinquencyList = delinquencyEffectivePauseHelper
                .calculateEffectiveDelinquencyList(savedDelinquencyList);
        loanDelinquencyData = this.delinquencyWritePlatformService.calculateDelinquencyData(loanDelinquencyData, effectiveDelinquencyList);
        log.debug("Processing Loan {} with {} overdue days since date {}", loanDelinquencyData.getLoanId(),
                loanDelinquencyData.getOverdueDays(), loanDelinquencyData.getOverdueSinceDate());
        // Set or Unset the Delinquency Classification Tag
        if (loanDelinquencyData.getOverdueDays() > 0) {
            this.delinquencyWritePlatformService.applyDelinquencyTagToLoan(loanDelinquencyData, effectiveDelinquencyList);
        } else {
            this.delinquencyWritePlatformService.removeDelinquencyTagToLoan(loanDelinquencyData.getLoan());
        }
    }

    @Override
    public void setLoanDelinquencyTag(Loan loan, LocalDate transactionDate, List<LoanDelinquencyActionData> effectiveDelinquencyList) {
        LoanScheduleDelinquencyData loanDelinquencyData = new LoanScheduleDelinquencyData(loan.getId(), transactionDate, null, loan);
        loanDelinquencyData = this.delinquencyWritePlatformService.calculateDelinquencyData(loanDelinquencyData, effectiveDelinquencyList);
        log.debug("Processing Loan {} with {} overdue days since date {}", loanDelinquencyData.getLoanId(),
                loanDelinquencyData.getOverdueDays(), loanDelinquencyData.getOverdueSinceDate());
        // Set or Unset the Delinquency Classification Tag
        if (loanDelinquencyData.getOverdueDays() > 0) {
            this.delinquencyWritePlatformService.applyDelinquencyTagToLoan(loanDelinquencyData, effectiveDelinquencyList);
        } else {
            this.delinquencyWritePlatformService.removeDelinquencyTagToLoan(loanDelinquencyData.getLoan());
        }
    }

    @Override
    public LoanTransaction creditBalanceRefund(final Loan loan, final LocalDate transactionDate, final BigDecimal transactionAmount,
            final String noteText, final ExternalId externalId, PaymentDetail paymentDetail) {
        if (transactionDate.isAfter(DateUtils.getBusinessLocalDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.in.the.future",
                    "Loan: " + loan.getId() + ", Credit Balance Refund transaction cannot be created for the future.", loan.getId());
        }
        if (loan.isChargedOff() && DateUtils.isBefore(transactionDate, loan.getChargedOffOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.earlier.than.charge.off.date", "Loan: "
                    + loan.getId()
                    + " backdated transaction is not allowed. Transaction date cannot be earlier than the charge-off date of the loan",
                    loan.getId());
        }

        businessEventNotifierService.notifyPreBusinessEvent(new LoanCreditBalanceRefundPreBusinessEvent(loan));

        final Money refundAmount = Money.of(loan.getCurrency(), transactionAmount);
        LoanTransaction newCreditBalanceRefundTransaction = LoanTransaction.creditBalanceRefund(loan, loan.getOffice(), refundAmount,
                transactionDate, externalId, paymentDetail);

        loanDownPaymentTransactionValidator.validateAccountStatus(loan, LoanEvent.LOAN_CREDIT_BALANCE_REFUND);
        loanTransactionValidator.validateRefundDateIsAfterLastRepayment(loan, newCreditBalanceRefundTransaction.getTransactionDate());

        loanRefundService.creditBalanceRefund(loan, newCreditBalanceRefundTransaction);

        newCreditBalanceRefundTransaction = this.loanTransactionRepository.saveAndFlush(newCreditBalanceRefundTransaction);

        if (StringUtils.isNotBlank(noteText)) {
            final Note note = Note.loanTransactionNote(loan, newCreditBalanceRefundTransaction, noteText);
            this.noteRepository.save(note);
        }

        loanAccrualsProcessingService.processAccrualsOnInterestRecalculation(loan, loan.isInterestBearingAndInterestRecalculationEnabled(),
                true);

        journalEntryPoster.postJournalEntriesForLoanTransaction(newCreditBalanceRefundTransaction, false, false);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        businessEventNotifierService
                .notifyPostBusinessEvent(new LoanCreditBalanceRefundPostBusinessEvent(newCreditBalanceRefundTransaction));

        return newCreditBalanceRefundTransaction;
    }

    @Override
    public LoanTransaction makeRefundForActiveLoan(Long accountId, CommandProcessingResultBuilder builderResult, LocalDate transactionDate,
            BigDecimal transactionAmount, PaymentDetail paymentDetail, String noteText, ExternalId txnExternalId) {
        final Loan loan = this.loanAccountAssembler.assembleFrom(accountId);
        return postRefundForActiveLoan(loan, builderResult, transactionDate, transactionAmount, paymentDetail, noteText, txnExternalId,
                false);
    }

    @Override
    public LoanTransaction makeRefundFromParkedExcess(Long accountId, CommandProcessingResultBuilder builderResult,
            LocalDate transactionDate, BigDecimal transactionAmount, PaymentDetail paymentDetail, String noteText,
            ExternalId txnExternalId) {
        final Loan loan = this.loanAccountAssembler.assembleFrom(accountId);
        validateRefundFromParkedExcess(loan, transactionDate, transactionAmount);
        return postRefundForActiveLoan(loan, builderResult, transactionDate, transactionAmount, paymentDetail, noteText, txnExternalId,
                true);
    }

    private static final String EXCESS_REFUND_SUB_TYPE = "EXCESS_REFUND";

    /**
     * The rules of a refund paid out of the parked excess, checked before the rules every refund shares. The amount
     * limit and the overdue rule come from {@link ParkedExcessRefundLimit}, which the refund template uses too.
     */
    void validateRefundFromParkedExcess(final Loan loan, final LocalDate transactionDate, final BigDecimal transactionAmount) {
        final Long loanId = loan.getId();
        if (!loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.refund.excess.parking.not.enabled",
                    "Loan: " + loanId + " does not have excess payment parking enabled.", loanId);
        }
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        if (!DateUtils.isEqual(transactionDate, businessDate)) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.refund.excess.date.must.be.business.date",
                    "A refund of parked excess must be dated on the business date " + businessDate + "; " + transactionDate
                            + " is not allowed.",
                    transactionDate, businessDate);
        }
        if (!loan.getStatus().isActive()) {
            final String remedy = loan.getStatus().isOverpaid() ? " Use credit balance refund for an overpaid loan." : "";
            throw new GeneralPlatformDomainRuleException("error.msg.loan.refund.excess.loan.not.active",
                    "Loan: " + loanId + " is not active; parked excess can only be refunded on an active loan." + remedy, loanId);
        }
        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, businessDate);
        if (!limit.matchesTransactions()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.refund.excess.parked.amount.mismatch",
                    "Loan: " + loanId + " has " + limit.parked().getAmount() + " stored as parked excess, but its transactions add up to "
                            + limit.parkedInTransactions().getAmount()
                            + ". Nothing can be refunded until they agree: reprocess the loan's transactions and check the result.",
                    loanId, limit.parked().getAmount(), limit.parkedInTransactions().getAmount());
        }
        if (!limit.parked().isGreaterThanZero()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.refund.no.parked.excess",
                    "Loan: " + loanId + " holds no parked excess to refund.", loanId);
        }
        if (limit.hasOverdueInstallment()) {
            final LoanRepaymentScheduleInstallment overdue = limit.oldestOverdue();
            final BigDecimal outstanding = overdue.getTotalOutstanding(loan.getCurrency()).getAmount();
            throw new GeneralPlatformDomainRuleException("error.msg.loan.refund.excess.installment.overdue",
                    "Loan: " + loanId + " has an installment due on " + overdue.getDueDate() + " with " + outstanding
                            + " outstanding while " + limit.parked().getAmount() + " is parked. Run the job 'Loan Payment From Excess"
                            + " Amount' (or wait for its next run) so the parked excess is applied to it, then refund what is left.",
                    loanId, overdue.getDueDate(), outstanding, limit.parked().getAmount());
        }
        final Money refundAmount = Money.of(loan.getCurrency(), transactionAmount);
        if (!refundAmount.isGreaterThanZero() || refundAmount.isGreaterThan(limit.refundable())) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.refund.exceeds.refundable.excess",
                    "Refund amount " + refundAmount.getAmount() + " must be greater than zero and not more than the refundable parked"
                            + " excess " + limit.refundable().getAmount() + " (parked " + limit.parked().getAmount()
                            + ", kept for installments and charges already due " + limit.dueNow().getAmount() + ").",
                    refundAmount.getAmount(), limit.refundable().getAmount(), limit.parked().getAmount(), limit.dueNow().getAmount());
        }
    }

    private LoanTransaction postRefundForActiveLoan(final Loan loan, final CommandProcessingResultBuilder builderResult,
            final LocalDate transactionDate, final BigDecimal transactionAmount, final PaymentDetail paymentDetail, final String noteText,
            final ExternalId txnExternalId, final boolean fromParkedExcess) {
        checkClientOrGroupActive(loan);
        loanTransactionValidator.validateTransactionDateNotBeforeLastUserTransactionDate(loan, transactionDate, null);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanRefundPreBusinessEvent(loan));

        final Money refundAmount = Money.of(loan.getCurrency(), transactionAmount);
        if (loan.isChargedOff() && DateUtils.isBefore(transactionDate, loan.getChargedOffOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.earlier.than.charge.off.date", "Loan: "
                    + loan.getId()
                    + " backdated transaction is not allowed. Transaction date cannot be earlier than the charge-off date of the loan",
                    loan.getId());
        }
        final LoanTransaction newRefundTransaction = LoanTransaction.refundForActiveLoan(loan.getOffice(), refundAmount, paymentDetail,
                transactionDate, txnExternalId);
        if (fromParkedExcess) {
            // The portion marks the refund as paid out of the parked excess: the transaction processor, the journal
            // entries and every replay read it instead of the loan's parking flag.
            newRefundTransaction.setExcessPayment(refundAmount);
            newRefundTransaction.updateTransactionMetaData(new TransactionMetaData(EXCESS_REFUND_SUB_TYPE).serialize());
        }
        loanTransactionValidator.validateRefundDateIsAfterLastRepayment(loan, newRefundTransaction.getTransactionDate());
        final boolean allowTransactionsOnHoliday = this.configurationDomainService.allowTransactionsOnHolidayEnabled();
        final List<Holiday> holidays = this.holidayRepository.findByOfficeIdAndGreaterThanDate(loan.getOfficeId(), transactionDate,
                HolidayStatusType.ACTIVE.getValue());
        final WorkingDays workingDays = this.workingDaysRepository.findOne();
        final boolean allowTransactionsOnNonWorkingDay = this.configurationDomainService.allowTransactionsOnNonWorkingDayEnabled();

        loanDownPaymentTransactionValidator.validateAccountStatus(loan, LoanEvent.LOAN_REFUND);
        loanTransactionValidator.validateRepaymentDateIsOnHoliday(newRefundTransaction.getTransactionDate(), allowTransactionsOnHoliday,
                holidays);
        loanTransactionValidator.validateRepaymentDateIsOnNonWorkingDay(newRefundTransaction.getTransactionDate(), workingDays,
                allowTransactionsOnNonWorkingDay);
        loanTransactionValidator.validateActivityNotBeforeClientOrGroupTransferDate(loan, LoanEvent.LOAN_REFUND,
                newRefundTransaction.getTransactionDate());
        loanRefundService.makeRefundForActiveLoan(loan, newRefundTransaction);

        this.loanTransactionRepository.saveAndFlush(newRefundTransaction);

        if (StringUtils.isNotBlank(noteText)) {
            final Note note = Note.loanTransactionNote(loan, newRefundTransaction, noteText);
            this.noteRepository.save(note);
        }

        loanAccrualsProcessingService.processAccrualsOnInterestRecalculation(loan, loan.isInterestBearingAndInterestRecalculationEnabled(),
                true);

        // A refund un-allocates installments and can reopen a closed loan, so the delinquency classification has to be
        // re-derived here as it is for a repayment. Without this the loan carries whatever tag it held at closure until
        // the next COB.
        setLoanDelinquencyTag(loan, transactionDate);

        journalEntryPoster.postJournalEntriesForLoanTransaction(newRefundTransaction, false, false);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        businessEventNotifierService.notifyPostBusinessEvent(new LoanRefundPostBusinessEvent(newRefundTransaction));

        builderResult.withEntityId(newRefundTransaction.getId()).withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId())
                .withGroupId(loan.getGroupId());

        return newRefundTransaction;
    }

    @Override
    public LoanTransaction foreCloseLoan(Loan loan, final LocalDate foreClosureDate, final String noteText, final ExternalId externalId,
            Map<Long, BigDecimal> foreclosureChargePercentageMap, Map<String, Object> changes, final BigDecimal expectedForeclosureAmount) {

        if (loan.isChargedOff() && DateUtils.isBefore(foreClosureDate, loan.getChargedOffOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.earlier.than.charge.off.date", "Loan: "
                    + loan.getId()
                    + " backdated transaction is not allowed. Transaction date cannot be earlier than the charge-off date of the loan",
                    loan.getId());
        }
        loanTransactionValidator.validateTransactionDateNotBeforeLastUserTransactionDate(loan, foreClosureDate, null);
        businessEventNotifierService.notifyPreBusinessEvent(new LoanForeClosurePreBusinessEvent(loan, foreClosureDate));
        loanBalanceService.updateLoanSummaryDerivedFields(loan);
        MonetaryCurrency currency = loan.getCurrency();
        List<Long> transactionIds = new ArrayList<>();
        List<LoanTransaction> newTransactions = new ArrayList<>();
        List<LoanTransaction> transactionsToJournal = new ArrayList<>();

        final ScheduleGeneratorDTO scheduleGeneratorDTO = null;

        Map<Long, BigDecimal> mergedChargePercentages = foreclosureChargeHelper.mergeForeclosureChargesFromLoanProduct(loan,
                foreclosureChargePercentageMap);
        final boolean updateCharges = true;
        LoanRepaymentScheduleInstallment foreCloseDetail = loanBalanceService.fetchLoanForeclosureDetail(loan, foreClosureDate,
                mergedChargePercentages, updateCharges);
        Money foreclosureFee = foreclosureChargeHelper.sumActiveForeclosureChargeAmounts(loan);

        updateInstallmentsPostDate(loan, foreClosureDate);
        loanBalanceService.updateLoanSummaryDerivedFields(loan);
        loanBalanceService.applyForeclosureRoundingToLoan(loan, foreCloseDetail);

        Money payPrincipal = foreCloseDetail.getPrincipal(currency);

        // Consume the parked-excess pool first so the foreclosure payment covers only the remainder. The excess
        // transaction is attached to the loan unsaved, exactly like the foreclosure payment: the foreclosure
        // reprocess then processes it as a new transaction (no reverse-and-replay of a persisted copy) and it is
        // persisted together with the payment afterwards.
        final LoanTransaction excessRepayment = applyExcessToForeclosureDetail(loan, foreClosureDate, foreCloseDetail, currency);

        LoanTransaction payment = foreclosureChargeHelper.createForeclosurePaymentTransaction(loan, foreCloseDetail, foreClosureDate,
                externalId);

        if (configurationDomainService.isForeclosureExpectedAmountValidationEnabled()) {
            final BigDecimal actualForeclosureAmount = payment == null ? BigDecimal.ZERO : payment.getAmount();
            loanForeclosureValidator.validateExpectedForeclosureAmount(loan, expectedForeclosureAmount, actualForeclosureAmount);
        }

        // When the pool covers the whole payable there is no foreclosure payment; the excess transaction then takes
        // its place for fee sync, charge linking, validation, the note and the post event.
        final LoanTransaction settlingTransaction = payment != null ? payment : excessRepayment;
        if (settlingTransaction == null) {
            // Nothing payable and no parked pool to close the loan with: refuse rather than foreclose without a closing
            // transaction (and without the foreclosure validation, which needs one).
            throw new GeneralPlatformDomainRuleException("error.msg.loan.foreclosure.nothing.payable",
                    "Loan: " + loan.getId() + " has no foreclosure amount payable on " + foreClosureDate, loan.getId(), foreClosureDate);
        }
        if (payment == null && excessRepayment != null) {
            // Consumers identify the closing transaction by this tag; keep that contract when the pool covers it all.
            excessRepayment.updateTransactionMetaData(new TransactionMetaData("FORECLOSURE").serialize());
            // It is the transaction the caller gets back, so it must carry the external id sent with the foreclosure.
            if (externalId != null && !externalId.isEmpty()) {
                excessRepayment.updateExternalId(externalId);
            }
        }

        if (foreclosureFee.isGreaterThanZero()) {
            foreclosureChargeHelper.syncForeclosureFeeOnRepaymentSchedule(loan, foreclosureFee);
        }

        // the schedule is final now (truncated to the foreclosure date, rounded, foreclosure fee applied): accrue up to
        // the foreclosure date before the payment is applied, so the payment settles what was accrued
        loanAccrualsProcessingService.processAccrualsOnLoanForeClosure(loan, foreClosureDate);

        foreclosureChargeHelper.linkForeclosureChargesToPaymentTransactionAndMarkAsPaid(loan, settlingTransaction);
        loanForeclosureValidator.validateForForeclosure(loan, settlingTransaction.getTransactionDate());
        if (payment != null) {
            payment.updateLoan(loan);
            newTransactions.add(payment);
        }
        // Saved after the payment, the order replays use (same date: customer payment, then sweep); replays sort by
        // LoanTransactionComparator either way.
        if (excessRepayment != null) {
            newTransactions.add(excessRepayment);
        }
        loanDownPaymentTransactionValidator.validateAccountStatus(loan, LoanEvent.LOAN_FORECLOSURE);
        // The excess transaction and the payment must stay out of the database until the foreclosure replay has
        // processed them: any query issued while they hang off the loan (the handler's chronology check, the
        // rounding-mode lookup inside the processor) would auto-flush them with empty portions, and the replay
        // would then treat them as existing transactions to reverse and replace (ghost rows, lost metadata).
        final LoanTransaction foreclosurePayment = payment;
        final Loan foreclosingLoan = loan;
        flushModeHandler.withFlushMode(FlushModeType.COMMIT, () -> {
            if (excessRepayment != null) {
                foreclosingLoan.addLoanTransaction(excessRepayment);
            }
            handleForeClosureTransactions(foreclosingLoan, foreclosurePayment, scheduleGeneratorDTO);
        });

        LoanTransaction savedPayment = null;
        if (!newTransactions.isEmpty()) {
            savedPayment = persistLoanTransactions(loan, newTransactions, transactionIds, transactionsToJournal, settlingTransaction);
            newTransactions.clear();
        }
        if (savedPayment != null) {
            payment = savedPayment;
        }

        loanAccrualsProcessingService.reprocessExistingAccruals(loan, true);
        if (loan.isInterestBearingAndInterestRecalculationEnabled()) {
            loanAccrualsProcessingService.processIncomePostingAndAccruals(loan, true);
        }

        if (!newTransactions.isEmpty()) {
            persistLoanTransactions(loan, newTransactions, transactionIds, transactionsToJournal);
            newTransactions.clear();
        }
        loanLifecycleStateMachine.determineAndTransition(loan, foreClosureDate);
        changes.put("transactions", transactionIds);
        changes.put("eventAmount", payPrincipal.getAmount().negate());

        loan = loanAccountService.saveAndFlushLoanWithDataIntegrityViolationChecks(loan);

        if (StringUtils.isNotBlank(noteText)) {
            changes.put("note", noteText);
            final Note note = Note.loanNote(loan, noteText);
            this.noteRepository.save(note);
        }
        postJournalEntriesForTransactions(transactionsToJournal);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        if (payment != null) {
            businessEventNotifierService.notifyPostBusinessEvent(new LoanForeClosurePostBusinessEvent(payment));
        }
        return payment;
    }

    /**
     * Builds the REPAYMENT_FROM_EXCESS_AMOUNT that consumes the parked pool on foreclosure and reduces the foreclosure
     * detail by the same amount (principal, interest, fees, penalties order). The transaction is returned unprocessed
     * and unsaved: the caller attaches it to the loan so the foreclosure reprocess allocates it at installment level
     * and rebuilds the (then zero) pool from the replay. Returns null when there is nothing to apply.
     */
    private LoanTransaction applyExcessToForeclosureDetail(final Loan loan, final LocalDate foreClosureDate,
            final LoanRepaymentScheduleInstallment foreCloseDetail, final MonetaryCurrency currency) {
        if (!loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking()) {
            return null;
        }
        final BigDecimal totalExcess = loan.getTotalExcessPaymentAmount();
        if (totalExcess == null || totalExcess.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }

        // The whole pool goes into the foreclosure: a pool larger than the payable closes the loan and the surplus
        // becomes the sweep's overpayment portion (loan OVERPAID, refunded with a credit balance refund), so no parked
        // money is left behind on a closed loan.
        final Money excessToApply = Money.of(currency, totalExcess);

        // Create REPAYMENT_FROM_EXCESS_AMOUNT transaction (actual processing deferred to reprocessing).
        final LoanTransaction excessRepayment = LoanTransaction.repaymentType(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT,
                loan.getOffice(), excessToApply, null, foreClosureDate, externalIdFactory.create(), null);
        excessRepayment.updateLoan(loan);

        // Reduce foreCloseDetail so the foreclosure payment covers only the remainder.
        // Allocation order: principal, interest, fees, penalties.
        // The actual installment-level allocation is handled by the transaction processor during reprocessing.
        Money remaining = excessToApply;

        Money principalReduction = remaining.isGreaterThan(foreCloseDetail.getPrincipal(currency)) ? foreCloseDetail.getPrincipal(currency)
                : remaining;
        foreCloseDetail.setPrincipal(foreCloseDetail.getPrincipal(currency).minus(principalReduction).getAmount());
        remaining = remaining.minus(principalReduction);

        if (remaining.isGreaterThanZero()) {
            Money interestReduction = remaining.isGreaterThan(foreCloseDetail.getInterestCharged(currency))
                    ? foreCloseDetail.getInterestCharged(currency)
                    : remaining;
            foreCloseDetail.setInterestCharged(foreCloseDetail.getInterestCharged(currency).minus(interestReduction).getAmount());
            remaining = remaining.minus(interestReduction);
        }

        if (remaining.isGreaterThanZero()) {
            Money feeReduction = remaining.isGreaterThan(foreCloseDetail.getFeeChargesCharged(currency))
                    ? foreCloseDetail.getFeeChargesCharged(currency)
                    : remaining;
            foreCloseDetail.setFeeChargesCharged(foreCloseDetail.getFeeChargesCharged(currency).minus(feeReduction).getAmount());
            remaining = remaining.minus(feeReduction);
        }

        if (remaining.isGreaterThanZero()) {
            Money penaltyReduction = remaining.isGreaterThan(foreCloseDetail.getPenaltyChargesCharged(currency))
                    ? foreCloseDetail.getPenaltyChargesCharged(currency)
                    : remaining;
            foreCloseDetail.setPenaltyCharges(foreCloseDetail.getPenaltyChargesCharged(currency).minus(penaltyReduction).getAmount());
        }

        // The whole pool is consumed by the excess repayment (a surplus beyond the payable becomes its overpayment
        // portion); the foreclosure reprocess resets the pool and rebuilds it (to zero) from the transaction replay.
        return excessRepayment;
    }

    private LoanTransaction persistLoanTransactions(Loan loan, List<LoanTransaction> transactions, List<Long> transactionIds,
            List<LoanTransaction> transactionsToJournal, LoanTransaction transactionToReturn) {
        LoanTransaction savedReference = null;
        for (LoanTransaction transaction : transactions) {
            LoanTransaction savedTransaction = loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(transaction);
            // Transactions attached to the loan before reprocessing (foreclosure payment, excess repayment) must not be
            // added a second time.
            if (!loan.getLoanTransactions().contains(savedTransaction)) {
                loan.addLoanTransaction(savedTransaction);
            }
            if (transactionsToJournal != null) {
                transactionsToJournal.add(savedTransaction);
            }
            if (transactionIds != null) {
                transactionIds.add(savedTransaction.getId());
            }
            if (transactionToReturn == transaction) {
                savedReference = savedTransaction;
            }
        }
        return savedReference;
    }

    private void persistLoanTransactions(Loan loan, List<LoanTransaction> transactions, List<Long> transactionIds,
            List<LoanTransaction> transactionsToJournal) {
        persistLoanTransactions(loan, transactions, transactionIds, transactionsToJournal, null);
    }

    private void postJournalEntriesForTransactions(List<LoanTransaction> transactions) {
        for (LoanTransaction transaction : transactions) {
            journalEntryPoster.postJournalEntriesForLoanTransaction(transaction, false, false);
        }
    }

    @Override
    @Transactional
    public void disableStandingInstructionsLinkedToClosedLoan(Loan loan) {
        if ((loan != null) && (loan.getStatus() != null) && loan.getStatus().isClosed()) {
            final Integer standingInstructionStatus = StandingInstructionStatus.ACTIVE.getValue();
            final Collection<AccountTransferStandingInstruction> accountTransferStandingInstructions = this.standingInstructionRepository
                    .findByLoanAccountAndStatus(loan, standingInstructionStatus);

            if (!accountTransferStandingInstructions.isEmpty()) {
                for (AccountTransferStandingInstruction accountTransferStandingInstruction : accountTransferStandingInstructions) {
                    accountTransferStandingInstruction.updateStatus(StandingInstructionStatus.DISABLED.getValue());
                    this.standingInstructionRepository.save(accountTransferStandingInstruction);
                }
            }
        }
    }

    @Override
    public void updateAndSaveLoanCollateralTransactionsForIndividualAccounts(Loan loan, LoanTransaction loanTransaction) {
        if (loan.getLoanType().isIndividualAccount()) {
            Set<LoanCollateralManagement> loanCollateralManagements = loan.getLoanCollateralManagements();
            for (LoanCollateralManagement loanCollateralManagement : loanCollateralManagements) {
                if (loanTransaction != null) {
                    loanCollateralManagement.setLoanTransactionData(loanTransaction);
                }
                ClientCollateralManagement clientCollateralManagement = loanCollateralManagement.getClientCollateralManagement();

                if (loan.getStatus().isClosed()) {
                    loanCollateralManagement.setIsReleased(true);
                    BigDecimal quantity = loanCollateralManagement.getQuantity();
                    clientCollateralManagement.updateQuantity(clientCollateralManagement.getQuantity().add(quantity));
                    loanCollateralManagement.setClientCollateralManagement(clientCollateralManagement);
                }
            }
            this.loanCollateralManagementRepository.saveAll(loanCollateralManagements);
        }
    }

    @Override
    public Pair<LoanTransaction, LoanTransaction> makeRefund(final Loan loan, final ScheduleGeneratorDTO scheduleGeneratorDTO,
            final LoanTransactionType loanTransactionType, final LocalDate transactionDate, final BigDecimal transactionAmount,
            final PaymentDetail paymentDetail, final ExternalId txnExternalId, final Boolean interestRefundCalculationOverride) {
        // Pre-processing business event
        switch (loanTransactionType) {
            case MERCHANT_ISSUED_REFUND ->
                businessEventNotifierService.notifyPreBusinessEvent(new LoanTransactionMerchantIssuedRefundPreBusinessEvent(loan));
            case PAYOUT_REFUND ->
                businessEventNotifierService.notifyPreBusinessEvent(new LoanTransactionPayoutRefundPreBusinessEvent(loan));
            default ->
                throw new UnsupportedOperationException(String.format("Not configured loan transaction type: %s!", loanTransactionType));
        }
        LoanTransaction refundTransaction = LoanTransaction.refund(loan, loanTransactionType, transactionAmount, paymentDetail,
                transactionDate, txnExternalId);

        final boolean isTransactionChronologicallyLatest = loanTransactionService.isChronologicallyLatestRepaymentOrWaiver(loan,
                refundTransaction);

        final boolean shouldCreateInterestRefundTransaction = Objects.requireNonNullElseGet(interestRefundCalculationOverride,
                () -> loan.getLoanProductRelatedDetail().getSupportedInterestRefundTypes().stream()
                        .map(LoanSupportedInterestRefundTypes::getTransactionType)
                        .anyMatch(transactionType -> transactionType.equals(loanTransactionType)));
        LoanTransaction interestRefundTransaction = null;

        if (shouldCreateInterestRefundTransaction) {
            interestRefundTransaction = createInterestRefundLoanTransaction(loan, refundTransaction);
            if (interestRefundTransaction != null) {
                interestRefundTransaction.getLoanTransactionRelations().add(LoanTransactionRelation
                        .linkToTransaction(interestRefundTransaction, refundTransaction, LoanTransactionRelationTypeEnum.RELATED));
            }
        }

        final LoanRepaymentScheduleInstallment currentInstallment = loan.fetchLoanRepaymentScheduleInstallmentByDueDate(transactionDate);

        boolean processLatest = isTransactionChronologicallyLatest //
                && !loan.isForeclosure() //
                && !loan.hasChargesAffectedByBackdatedRepaymentLikeTransaction(refundTransaction) //
                && loanTransactionProcessingService.canProcessLatestTransactionOnly(loan, refundTransaction, currentInstallment); //
        if (processLatest) {
            loanTransactionProcessingService.processLatestTransaction(loan.getTransactionProcessingStrategyCode(), refundTransaction,
                    new TransactionCtx(loan.getCurrency(), loan.getRepaymentScheduleInstallments(), loan.getActiveCharges(),
                            new MoneyHolder(loan.getTotalOverpaidAsMoney()), null));
            loan.getLoanTransactions().add(refundTransaction);
            if (interestRefundTransaction != null) {
                loanTransactionProcessingService.processLatestTransaction(loan.getTransactionProcessingStrategyCode(),
                        interestRefundTransaction, new TransactionCtx(loan.getCurrency(), loan.getRepaymentScheduleInstallments(),
                                loan.getActiveCharges(), new MoneyHolder(loan.getTotalOverpaidAsMoney()), null));
                loan.addLoanTransaction(interestRefundTransaction);
            }
        } else {
            if (loan.isCumulativeSchedule() && loan.isInterestBearingAndInterestRecalculationEnabled()) {
                loanScheduleService.regenerateRepaymentScheduleWithInterestRecalculation(loan, scheduleGeneratorDTO);
            } else if (loan.isProgressiveSchedule() && ((loan.hasChargeOffTransaction() && loan.hasAccelerateChargeOffStrategy())
                    || loan.hasContractTerminationTransaction())) {
                loanScheduleService.regenerateRepaymentSchedule(loan, scheduleGeneratorDTO);
            }
            loan.getLoanTransactions().add(refundTransaction);
            if (interestRefundTransaction != null) {
                loan.addLoanTransaction(interestRefundTransaction);
            }

            reprocessLoanTransactionsService.reprocessTransactions(loan);
        }

        // Store and flush newly created transaction to generate PK
        loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(refundTransaction);
        if (interestRefundTransaction != null) {
            loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(interestRefundTransaction);
        }

        loanLifecycleStateMachine.determineAndTransition(loan, transactionDate);

        switch (loanTransactionType) {
            case MERCHANT_ISSUED_REFUND -> businessEventNotifierService
                    .notifyPostBusinessEvent(new LoanTransactionMerchantIssuedRefundPostBusinessEvent(refundTransaction));
            case PAYOUT_REFUND ->
                businessEventNotifierService.notifyPostBusinessEvent(new LoanTransactionPayoutRefundPostBusinessEvent(refundTransaction));
            default ->
                throw new UnsupportedOperationException(String.format("Not configured loan transaction type: %s!", loanTransactionType));
        }

        if (interestRefundTransaction != null) {
            businessEventNotifierService
                    .notifyPostBusinessEvent(new LoanTransactionInterestRefundPostBusinessEvent(interestRefundTransaction));
        }
        return Pair.of(refundTransaction, interestRefundTransaction);
    }

    @Override
    public void updateAndSavePostDatedChecksForIndividualAccount(final Loan loan, final LoanTransaction transaction) {
        if (loan.getLoanType().isIndividualAccount()) {
            // Mark Post Dated Check as paid.
            final Set<LoanTransactionToRepaymentScheduleMapping> loanTransactionToRepaymentScheduleMappings = transaction
                    .getLoanTransactionToRepaymentScheduleMappings();

            if (loanTransactionToRepaymentScheduleMappings != null) {
                for (LoanTransactionToRepaymentScheduleMapping loanTransactionToRepaymentScheduleMapping : loanTransactionToRepaymentScheduleMappings) {
                    LoanRepaymentScheduleInstallment loanRepaymentScheduleInstallment = loanTransactionToRepaymentScheduleMapping
                            .getLoanRepaymentScheduleInstallment();
                    if (loanRepaymentScheduleInstallment != null) {
                        final boolean isPaid = loanRepaymentScheduleInstallment.isNotFullyPaidOff();
                        PostDatedChecks postDatedChecks = this.postDatedChecksRepository
                                .getPendingPostDatedCheck(loanRepaymentScheduleInstallment);

                        if (postDatedChecks != null) {
                            if (!isPaid) {
                                postDatedChecks.setStatus(PostDatedChecksStatus.POST_DATED_CHECKS_PAID);
                            } else {
                                postDatedChecks.setStatus(PostDatedChecksStatus.POST_DATED_CHECKS_PENDING);
                            }
                            this.postDatedChecksRepository.saveAndFlush(postDatedChecks);
                        } else {
                            break;
                        }
                    }
                }
            }
        }
    }

    @Override
    public LoanTransaction applyInterestRefund(final Loan loan, final LoanRefundRequestData loanRefundRequest) {
        final PaymentDetail paymentDetail = null;
        final LocalDate transactionDate = DateUtils.getBusinessLocalDate();
        final BigDecimal refundAmount = loanRefundRequest.getTotalAmount();

        final LoanTransaction interestRefundTransaction = LoanTransaction.interestRefund(loan, loan.getOffice(), refundAmount,
                loanRefundRequest.getPrincipal(), loanRefundRequest.getInterest(), loanRefundRequest.getFeeCharges(),
                loanRefundRequest.getPenaltyCharges(), paymentDetail, transactionDate, externalIdFactory.create());
        interestRefundTransaction.updateLoan(loan);
        loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(interestRefundTransaction);
        loan.addLoanTransaction(interestRefundTransaction);
        journalEntryPoster.postJournalEntriesForLoanTransaction(interestRefundTransaction, false, false);

        return interestRefundTransaction;
    }

    private void updateInstallmentsPostDate(final Loan loan, final LocalDate transactionDate) {
        final List<LoanRepaymentScheduleInstallment> newInstallments = new ArrayList<>(loan.getRepaymentScheduleInstallments());
        final MonetaryCurrency currency = loan.getCurrency();
        Money totalPrincipal = Money.zero(currency);
        final Money[] balances = loanBalanceService.retrieveIncomeForOverlappingPeriod(loan, transactionDate);
        boolean isInterestComponent = true;
        for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
            if (!DateUtils.isAfter(transactionDate, installment.getDueDate())) {
                totalPrincipal = totalPrincipal.plus(installment.getPrincipal(currency));
                newInstallments.remove(installment);
                if (DateUtils.isEqual(transactionDate, installment.getDueDate())) {
                    isInterestComponent = false;
                }
            }

        }

        // Overdue-installment penalty charges (e.g. applied by the pre-foreclosure penalty event) keep a
        // m_loan_overdue_installment_charge row referencing the installment they were applied to. When that installment
        // is about to be dropped from the schedule below, the orphan delete would hit the FK from that join row.
        // Deactivating the charge nulls its overdueInstallmentCharge link (orphanRemoval) so the reference is cleared;
        // these charges sit on post-closure installments and are not part of the foreclosure payment.
        for (final LoanCharge loanCharge : loan.getActiveCharges()) {
            final LoanOverdueInstallmentCharge overdueInstallmentCharge = loanCharge.getOverdueInstallmentCharge();
            if (overdueInstallmentCharge != null && !newInstallments.contains(overdueInstallmentCharge.getInstallment())) {
                loanCharge.setActive(false);
            }
        }

        // A transaction keeps one m_loan_transaction_repayment_schedule_mapping row per installment it paid into, and
        // those rows are deleted together with the installments dropped below. The foreclosure accrual saves the loan
        // before the transactions are replayed against the truncated schedule; a transaction still holding a deleted
        // row at that point fails that save (EclipseLink merge of a removed entity). Drop those rows here, for the same
        // transactions the replay processes: it re-creates their links on the new schedule.
        for (final LoanTransaction loanTransaction : loanTransactionService.retrieveListOfTransactionsForReprocessing(loan)) {
            loanTransaction.getLoanTransactionToRepaymentScheduleMappings()
                    .removeIf(mapping -> !newInstallments.contains(mapping.getLoanRepaymentScheduleInstallment()));
        }

        for (LoanDisbursementDetails loanDisbursementDetails : loan.getDisbursementDetails()) {
            if (loanDisbursementDetails.actualDisbursementDate() == null) {
                totalPrincipal = Money.of(currency, totalPrincipal.getAmount().subtract(loanDisbursementDetails.principal()));
            }
        }

        LocalDate installmentStartDate = loan.getDisbursementDate();

        if (!newInstallments.isEmpty()) {
            installmentStartDate = newInstallments.get(newInstallments.size() - 1).getDueDate();
        }

        int installmentNumber = newInstallments.size();

        if (!isInterestComponent) {
            installmentNumber++;
        }

        final LoanRepaymentScheduleInstallment newInstallment = new LoanRepaymentScheduleInstallment(null, newInstallments.size() + 1,
                installmentStartDate, transactionDate, totalPrincipal.getAmount(), balances[0].getAmount(), balances[1].getAmount(),
                balances[2].getAmount(), isInterestComponent, null);
        newInstallment.updateInstallmentNumber(newInstallments.size() + 1);
        newInstallments.add(newInstallment);
        loan.updateLoanScheduleOnForeclosure(newInstallments);

        final Set<LoanCharge> charges = loan.getActiveCharges();
        final int penaltyWaitPeriod = 0;
        for (LoanCharge loanCharge : charges) {
            if (DateUtils.isAfter(loanCharge.getDueLocalDate(), transactionDate)) {
                loanCharge.setActive(false);
            } else if (loanCharge.getDueLocalDate() == null) {
                loanChargeService.recalculateLoanCharge(loan, loanCharge, penaltyWaitPeriod);
                loanCharge.updateWaivedAmount(currency);
            }
        }

        for (LoanTransaction loanTransaction : loan.getLoanTransactions()) {
            if (loanTransaction.isChargesWaiver()) {
                for (LoanChargePaidBy chargePaidBy : loanTransaction.getLoanChargesPaid()) {
                    if ((chargePaidBy.getLoanCharge().isDueDateCharge()
                            && DateUtils.isBefore(transactionDate, chargePaidBy.getLoanCharge().getDueLocalDate()))
                            || (chargePaidBy.getLoanCharge().isInstalmentFee() && chargePaidBy.getInstallmentNumber() != null
                                    && chargePaidBy.getInstallmentNumber() > installmentNumber)) {
                        loanChargeValidator.validateRepaymentTypeTransactionNotBeforeAChargeRefund(loanTransaction.getLoan(),
                                loanTransaction, "reversed");
                        loanTransaction.reverse();
                    }
                }

            }
        }
    }

    @Override
    public void settleParkedExcessAfterRepayment(final Loan loan, final LoanTransaction repaymentTransaction,
            final HolidayDetailDTO holidayDetailDto) {
        // A repayment value-dated before due dates that have since passed parks on its own date. Settle those due dates
        // from the pool now, each dated on its due date, as the nightly job would have done had the money arrived in
        // time. Runs before the payoff reclassification, which then finds nothing left to move.
        final LocalDate transactionDate = repaymentTransaction.getTransactionDate();
        if (repaymentTransaction.isRepayment() && DateUtils.isBeforeBusinessDate(transactionDate)) {
            settleParkedExcessForDueDatesFrom(loan, transactionDate.plusDays(1), true);
        }

        reclassifyParkedExcessOnPayoff(loan, repaymentTransaction, holidayDetailDto);
    }

    /**
     * When a repayment settles every installment while a parked-excess pool is still outstanding, the pool has nothing
     * left to settle and must become overpayment. The reclassification is posted as a REPAYMENT_FROM_EXCESS_AMOUNT for
     * the whole pool: the transaction processor finds no open installment, returns the full amount as the sweep's
     * overpayment portion, and the ledger moves the parking liability to the overpayment liability. Loan state must
     * never drop the pool without such a transaction.
     * <p>
     * It is dated on the loan's latest transaction, which is the paying transaction itself unless that was back-dated.
     * A back-dated one is replayed before the later transactions, so a sweep on its date would run while installments
     * they paid were still open (and keep the money parked), or before they parked the money it moves (and be refused
     * as unfunded).
     */
    void reclassifyParkedExcessOnPayoff(final Loan loan, final LoanTransaction repaymentTransaction,
            final HolidayDetailDTO holidayDetailDto) {
        if (repaymentTransaction.isRepaymentFromExcessAmount() || repaymentTransaction.isRecoveryRepayment() || loan.isClosedWrittenOff()
                || !loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking()) {
            // A recovery repayment on a written-off loan is not a payoff; a written-off loan cannot take a sweep
            // (status validation) and its pool is reported by the nightly job for manual handling instead.
            return;
        }
        final BigDecimal parkedPool = loan.getTotalExcessPaymentAmount();
        if (parkedPool == null || parkedPool.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        final boolean fullyPaidOff = !loan.getRepaymentScheduleInstallments().isEmpty()
                && loan.getRepaymentScheduleInstallments().stream().noneMatch(LoanRepaymentScheduleInstallment::isNotFullyPaidOff);
        if (!fullyPaidOff) {
            return;
        }
        final LocalDate latestTransactionDate = loan.getLastUserTransactionDate();
        final LocalDate reclassificationDate = DateUtils.isAfter(latestTransactionDate, repaymentTransaction.getTransactionDate())
                ? latestTransactionDate
                : repaymentTransaction.getTransactionDate();
        log.info("Loan [id={}] paid off with parked excess {} outstanding; reclassifying it to overpayment on {}.", loan.getId(),
                parkedPool, reclassificationDate);
        makeRepayment(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT, loan, reclassificationDate, parkedPool, null,
                "Parked excess reclassified to overpayment on payoff", externalIdFactory.create(), false, null, false, holidayDetailDto,
                true, false);
    }

    @Override
    public void sweepParkedExcessDueOn(final Loan loan, final LocalDate settleDate, final String note) {
        final MonetaryCurrency currency = loan.getCurrency();
        // Normally one sweep settles everything due. The loop re-reads the schedule after each posting (a sweep
        // replays the loan and can replace installment objects) and stops once nothing due is left, the pool
        // is empty, or a sweep did not reduce the pool.
        final int maxSweeps = loan.getRepaymentScheduleInstallments().size();
        for (int sweeps = 0; sweeps < maxSweeps; sweeps++) {
            final BigDecimal pool = loan.getTotalExcessPaymentAmount();
            if (pool == null || pool.compareTo(BigDecimal.ZERO) <= 0 || !loan.getStatus().isActive()) {
                return;
            }
            final List<LoanRepaymentScheduleInstallment> openInstallments = loan.getRepaymentScheduleInstallments().stream()
                    .filter(inst -> isOpen(inst, currency)).toList();
            if (openInstallments.isEmpty()) {
                // Reachable only when an installment has obligationsMet=false but nothing outstanding (stale flag).
                log.warn("Loan [id={}] holds a parked excess pool of {} but has no installment with an outstanding amount;"
                        + " schedule flags need review.", loan.getId(), pool);
                return;
            }
            // One sweep covers everything due on or before the settle date: the processor settles those installments
            // in the strategy's own order (OD/ADV pay interest/principal across all of them before fees/penalties).
            final List<LoanRepaymentScheduleInstallment> dueInstallments = openInstallments.stream()
                    .filter(inst -> !DateUtils.isAfter(inst.getDueDate(), settleDate)).toList();
            if (dueInstallments.isEmpty()) {
                return;
            }
            final BigDecimal outstanding = dueInstallments.stream().map(inst -> inst.getTotalOutstanding(currency).getAmount())
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            // When nothing is open beyond the due installments, draw the WHOLE pool rather than capping at the
            // outstanding amount: the processor applies what is due and returns the surplus as the sweep's overpayment
            // portion, which is what posts the reclassification journal entry (debit parking liability, credit
            // overpayment liability). Capping would leave the surplus parked on a loan with nothing left to settle.
            final boolean hasLaterOpenInstallment = openInstallments.size() > dueInstallments.size();
            final BigDecimal amount = hasLaterOpenInstallment ? pool.min(outstanding) : pool;
            // System generated: holiday / non-working-day validation is skipped, deferring it would let delinquency
            // accrue on money that was parked in time.
            makeRepayment(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT, loan, settleDate, amount, null, note,
                    externalIdFactory.create(), false, null, false, null, true, false);
            final BigDecimal poolAfterSweep = loan.getTotalExcessPaymentAmount();
            if (poolAfterSweep != null && poolAfterSweep.compareTo(pool) >= 0) {
                // The sweep applied nothing (it kept its amount parked), so another pass would post the same sweep
                // again. Leave it to the next run and flag it.
                log.warn("Loan [id={}] sweep of {} dated {} did not reduce the parked excess pool of {}; not repeating it.", loan.getId(),
                        amount, settleDate, pool);
                return;
            }
        }
    }

    @Override
    public void settleParkedExcessForDueDatesFrom(final Loan loan, final LocalDate fromDate, final boolean reconcilePenalties) {
        if (fromDate == null || !loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking() || !hasParkedExcess(loan)) {
            return;
        }
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        // Only after a back-dated repayment may a sweep be dated before later transactions (see sweepableFrom); after a
        // charge is added the latest user transaction stays the floor either way.
        final LocalDate notBefore = sweepableFrom(loan, reconcilePenalties);
        final List<LocalDate> dueDates = loan.getRepaymentScheduleInstallments().stream().map(LoanRepaymentScheduleInstallment::getDueDate)
                .filter(dueDate -> !DateUtils.isBefore(dueDate, fromDate) && !DateUtils.isAfter(dueDate, businessDate)
                        && !DateUtils.isBefore(dueDate, notBefore))
                .distinct().sorted().toList();
        // After a back-dated repayment, penalties levied after each due date (the installment looked overdue until this
        // money was applied) are removed, and those due by it are applied, before the sweep is sized. Not after a
        // charge
        // is added: nothing could be levied on a charge that did not exist, and the reconcile would reverse every
        // accrual dated after the due date.
        settleDueDates(loan, dueDates, reconcilePenalties, false);
    }

    @Override
    public void settleMissedParkedExcessDueDates(final Loan loan, final LocalDate businessDate) {
        if (!loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking() || !hasParkedExcess(loan) || !loan.getStatus().isActive()
                || loan.isNpa()) {
            // NPA: the reconcile levies penalties on NPA loans too, which the penalty job skips while
            // skip-npa-loans-for-overdue-penalty is on; such a loan keeps the run-date sweep.
            return;
        }
        // Without the penalty reconcile, a sweep dated on the missed due date would mark the installment met on time
        // while the penalties levied for its lateness stay: keep the run-date sweep then.
        final LoanOverduePenaltyPreTransactionEventService penaltyService = overduePenaltyEventServiceProvider.getIfAvailable();
        if (penaltyService == null || !penaltyService.isOverduePenaltyReconcileEnabled(loan)) {
            return;
        }
        // A due date is missed when no sweep was posted on or after it: the job did not run that night (or the money
        // arrived since). A due date on or before the latest sweep was handled then; an installment reopened afterwards
        // (a charge added later, a reversed payment) keeps the run-date sweep. Today's due date is left to the run-date
        // sweep as well: it is not late, and a reconcile as of today would levy the penalty the penalty job has not.
        final LocalDate latestSweepDate = loan.getLoanTransactions().stream()
                .filter(transaction -> transaction.isRepaymentFromExcessAmount() && transaction.isNotReversed())
                .map(LoanTransaction::getTransactionDate).max(LocalDate::compareTo).orElse(null);
        final LocalDate notBefore = sweepableFrom(loan, true);
        final List<LocalDate> missedDueDates = loan.getRepaymentScheduleInstallments().stream()
                .filter(installment -> isOpen(installment, loan.getCurrency()) && DateUtils.isBefore(installment.getDueDate(), businessDate)
                        && (latestSweepDate == null || DateUtils.isAfter(installment.getDueDate(), latestSweepDate))
                        && !DateUtils.isBefore(installment.getDueDate(), notBefore))
                .map(LoanRepaymentScheduleInstallment::getDueDate).distinct().sorted().toList();
        // The reconcile reverses every accrual dated after the due date, so it only runs when a penalty dated after the
        // due date is there to remove.
        settleDueDates(loan, missedDueDates, true, true);
    }

    @Override
    public void settleParkedExcessDueDatesAfterRefundUndo(final Loan loan, final LocalDate refundDate) {
        if (!loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking() || !hasParkedExcess(loan) || !loan.getStatus().isActive()) {
            return;
        }
        // A sweep dated on a past due date goes with the penalty reconcile, which removes the penalties levied for the
        // lateness. Where the reconcile does not run, that sweep would show the installment met on time while those
        // penalties stay, so the past due dates keep the nightly job's run-date sweep, as in
        // settleMissedParkedExcessDueDates: on an NPA loan (the reconcile levies what the penalty job skips there) and
        // where the reconcile is disabled.
        final LoanOverduePenaltyPreTransactionEventService penaltyService = overduePenaltyEventServiceProvider.getIfAvailable();
        final boolean pastDueDates = !loan.isNpa() && penaltyService != null && penaltyService.isOverduePenaltyReconcileEnabled(loan);
        // The business date's own due date is swept either way: it is not late, so it needs no reconcile, and the job's
        // run for today may be over, so left to the next run the installment would be paid a day late.
        final LocalDate businessDate = DateUtils.getBusinessLocalDate();
        final LocalDate notBefore = sweepableFrom(loan, true);
        final List<LocalDate> dueDates = loan.getRepaymentScheduleInstallments().stream().map(LoanRepaymentScheduleInstallment::getDueDate)
                .filter(dueDate -> DateUtils.isAfter(dueDate, refundDate) && !DateUtils.isAfter(dueDate, businessDate)
                        && !DateUtils.isBefore(dueDate, notBefore) && (pastDueDates || !DateUtils.isBefore(dueDate, businessDate)))
                .distinct().sorted().toList();
        // The reconcile reverses every accrual dated after the due date, so it only runs when a penalty dated after the
        // due date is there to remove.
        settleDueDates(loan, dueDates, pastDueDates, true);
    }

    /**
     * Sweeps each due date, dated on it, while money is parked. With {@code reconcilePenalties} the overdue penalties
     * are reconciled to the due date first (with {@code onlyToRemovePenalties}, only when an active penalty is dated
     * after it); the sweep's own post-event recompute then re-levies through the business date only what is still
     * overdue.
     */
    private void settleDueDates(final Loan loan, final List<LocalDate> dueDates, final boolean reconcilePenalties,
            final boolean onlyToRemovePenalties) {
        for (final LocalDate dueDate : dueDates) {
            if (!hasParkedExcess(loan) || !loan.getStatus().isActive()) {
                return;
            }
            if (!hasOpenInstallmentDueOnOrBefore(loan, dueDate)) {
                continue;
            }
            final LoanOverduePenaltyPreTransactionEventService penaltyService = reconcilePenalties
                    ? overduePenaltyEventServiceProvider.getIfAvailable()
                    : null;
            if (penaltyService != null && (!onlyToRemovePenalties || hasActiveOverduePenaltyAfter(loan, dueDate))) {
                penaltyService.reconcileOverduePenaltiesUpToDate(loan, dueDate);
            }
            sweepParkedExcessDueOn(loan, dueDate, "Parked excess applied on due date");
        }
    }

    /**
     * The earliest date a sweep may be dated on. A sweep is a user transaction for the back-dating check, so while that
     * check is enforced it cannot precede the latest user transaction (what is left is swept on the business date).
     * Where back-dating is allowed and {@code beforeLaterTransactions} is set, it may: what the sweep draws has been in
     * the pool since its due date (due installments are settled before anything parks), so no later sweep loses its
     * funding. A later refund of parked excess keeps its funding as well: the sweep is sized from what is parked now,
     * which is already net of that refund, and a sweep that would still leave it short is refused on replay. A later
     * charge refund still refuses any repayment-type transaction dated before it, so that stays the floor. Other date
     * rules (client transfer date, closed accounting period, hold-guarantee products) are not predicted here: a
     * back-dated repayment has already passed them at an earlier date, and the nightly job falls back to its run-date
     * sweep when one refuses.
     */
    private LocalDate sweepableFrom(final Loan loan, final boolean beforeLaterTransactions) {
        if (beforeLaterTransactions && !configurationDomainService.isEnforceLoanTransactionNotBeforeLastUserTransactionEnabled()) {
            return loan.getLoanTransactions().stream().filter(LoanTransaction::isChargeRefund).map(LoanTransaction::getTransactionDate)
                    .max(LocalDate::compareTo).orElse(null);
        }
        return loan.getLastUserTransactionDate();
    }

    private static boolean hasActiveOverduePenaltyAfter(final Loan loan, final LocalDate date) {
        return loan.getLoanCharges().stream().anyMatch(
                charge -> charge.isActive() && charge.isOverdueInstallmentCharge() && DateUtils.isAfter(charge.getDueLocalDate(), date));
    }

    private boolean hasParkedExcess(final Loan loan) {
        final BigDecimal pool = loan.getTotalExcessPaymentAmount();
        return pool != null && pool.compareTo(BigDecimal.ZERO) > 0;
    }

    private static boolean isOpen(final LoanRepaymentScheduleInstallment installment, final MonetaryCurrency currency) {
        // One rule for the sweep and for a refund of parked excess, so a refund is refused for exactly what the job
        // sweeps.
        return ParkedExcessRefundLimit.isOpen(installment, currency);
    }

    private boolean hasOpenInstallmentDueOnOrBefore(final Loan loan, final LocalDate date) {
        return loan.getRepaymentScheduleInstallments().stream()
                .anyMatch(inst -> !DateUtils.isAfter(inst.getDueDate(), date) && isOpen(inst, loan.getCurrency()));
    }

    @SuppressWarnings("null")
    private void makeRepayment(final Loan loan, final LoanTransaction repaymentTransaction,
            final ScheduleGeneratorDTO scheduleGeneratorDTO) {
        loanChargeValidator.validateRepaymentTypeTransactionNotBeforeAChargeRefund(loan, repaymentTransaction, "created");
        loanDownPaymentHandlerService.handleRepaymentOrRecoveryOrWaiverTransaction(loan, repaymentTransaction, null, scheduleGeneratorDTO);
    }

    /**
     * Creates ACCRUAL_SUSPENSE_REVERSE transactions for interest/fee/penalty portions paid in a repayment for NPA loans
     */
    private LoanTransaction createAccrualSuspenseReverseForRepayment(final Loan loan, final LoanTransaction repaymentTransaction) {
        BigDecimal interestPortion = repaymentTransaction.getInterestPortion();
        BigDecimal feePortion = repaymentTransaction.getFeeChargesPortion();
        BigDecimal penaltyPortion = repaymentTransaction.getPenaltyChargesPortion();

        // Calculate available ACCRUAL_SUSPENSE balance to ensure we don't reverse more than available
        BigDecimal availableSuspenseInterest = BigDecimal.ZERO;
        BigDecimal availableSuspenseFee = BigDecimal.ZERO;
        BigDecimal availableSuspensePenalty = BigDecimal.ZERO;

        for (LoanTransaction transaction : loan.getLoanTransactions()) {
            if (transaction.isNotReversed()) {
                LoanTransactionType type = transaction.getTypeOf();
                if (type.equals(LoanTransactionType.ACCRUAL_SUSPENSE)) {
                    availableSuspenseInterest = availableSuspenseInterest.add(MathUtil.nullToZero(transaction.getInterestPortion()));
                    availableSuspenseFee = availableSuspenseFee.add(MathUtil.nullToZero(transaction.getFeeChargesPortion()));
                    availableSuspensePenalty = availableSuspensePenalty.add(MathUtil.nullToZero(transaction.getPenaltyChargesPortion()));
                } else if (type.equals(LoanTransactionType.ACCRUAL_SUSPENSE_REVERSE)) {
                    availableSuspenseInterest = availableSuspenseInterest.subtract(MathUtil.nullToZero(transaction.getInterestPortion()));
                    availableSuspenseFee = availableSuspenseFee.subtract(MathUtil.nullToZero(transaction.getFeeChargesPortion()));
                    availableSuspensePenalty = availableSuspensePenalty
                            .subtract(MathUtil.nullToZero(transaction.getPenaltyChargesPortion()));
                }
            }
        }

        // Cap reverse amounts to available suspense balance (for partial payments)
        interestPortion = capAmountToAvailable(interestPortion, availableSuspenseInterest);
        feePortion = capAmountToAvailable(feePortion, availableSuspenseFee);
        penaltyPortion = capAmountToAvailable(penaltyPortion, availableSuspensePenalty);

        // Only create reverse transaction if there are non-zero interest/fee/penalty portions
        BigDecimal totalAmount = MathUtil.add(interestPortion, feePortion, penaltyPortion);
        if (MathUtil.isGreaterThanZero(totalAmount)) {

            LoanTransaction suspenseReverseTransaction = LoanTransaction.accrualSuspenseReverseTransaction(loan, loan.getOffice(),
                    repaymentTransaction.getTransactionDate(), totalAmount, interestPortion, feePortion, penaltyPortion,
                    externalIdFactory.create());

            // Copy charge payment mappings from repayment transaction for proper journal entry accounting
            // This ensures charge-specific GL account mappings are used
            if (repaymentTransaction.getLoanChargesPaid() != null && !repaymentTransaction.getLoanChargesPaid().isEmpty()) {
                for (LoanChargePaidBy originalChargePaidBy : repaymentTransaction.getLoanChargesPaid()) {
                    LoanCharge loanCharge = originalChargePaidBy.getLoanCharge();
                    BigDecimal chargeAmount = originalChargePaidBy.getAmount();
                    Integer installmentNumber = originalChargePaidBy.getInstallmentNumber();

                    // Only copy charges that match the fee/penalty portions being reversed
                    boolean isPenaltyCharge = loanCharge.isPenaltyCharge();
                    boolean hasMatchingPortion = (isPenaltyCharge && MathUtil.isGreaterThanZero(penaltyPortion))
                            || (!isPenaltyCharge && MathUtil.isGreaterThanZero(feePortion));

                    if (hasMatchingPortion) {
                        LoanChargePaidBy newChargePaidBy = new LoanChargePaidBy(suspenseReverseTransaction, loanCharge, chargeAmount,
                                installmentNumber, configurationDomainService.getTaxRoundingMode());
                        suspenseReverseTransaction.getLoanChargesPaid().add(newChargePaidBy);
                    }
                }
            }

            // Create repayment schedule mappings proportional to capped amounts
            // This ensures mappings reflect only the suspense balance being reversed, not the full repayment
            if (repaymentTransaction.getLoanTransactionToRepaymentScheduleMappings() != null
                    && !repaymentTransaction.getLoanTransactionToRepaymentScheduleMappings().isEmpty()) {
                List<LoanTransactionToRepaymentScheduleMapping> newMappings = new ArrayList<>();
                MonetaryCurrency currency = loan.getCurrency();

                // Calculate total portions from repayment to distribute capped amounts proportionally
                BigDecimal totalRepaymentInterest = BigDecimal.ZERO;
                BigDecimal totalRepaymentFee = BigDecimal.ZERO;
                BigDecimal totalRepaymentPenalty = BigDecimal.ZERO;
                for (LoanTransactionToRepaymentScheduleMapping originalMapping : repaymentTransaction
                        .getLoanTransactionToRepaymentScheduleMappings()) {
                    totalRepaymentInterest = totalRepaymentInterest.add(MathUtil.nullToZero(originalMapping.getInterestPortion()));
                    totalRepaymentFee = totalRepaymentFee.add(MathUtil.nullToZero(originalMapping.getFeeChargesPortion()));
                    totalRepaymentPenalty = totalRepaymentPenalty.add(MathUtil.nullToZero(originalMapping.getPenaltyChargesPortion()));
                }

                for (LoanTransactionToRepaymentScheduleMapping originalMapping : repaymentTransaction
                        .getLoanTransactionToRepaymentScheduleMappings()) {
                    LoanRepaymentScheduleInstallment installment = originalMapping.getLoanRepaymentScheduleInstallment();
                    Money principalPortion = Money.zero(currency); // No principal in reverse suspense

                    // Calculate proportional amounts based on capped values
                    Money interestPortionMoney = Money.zero(currency);
                    Money feeChargesPortion = Money.zero(currency);
                    Money penaltyChargesPortion = Money.zero(currency);

                    // Proportionally distribute capped interest portion
                    if (totalRepaymentInterest.compareTo(BigDecimal.ZERO) > 0 && interestPortion != null
                            && interestPortion.compareTo(BigDecimal.ZERO) > 0) {
                        BigDecimal originalInterest = MathUtil.nullToZero(originalMapping.getInterestPortion());
                        if (originalInterest.compareTo(BigDecimal.ZERO) > 0) {
                            // Calculate proportional share: (originalInterest / totalRepaymentInterest) *
                            // cappedInterestPortion
                            BigDecimal proportionalInterest = originalInterest.multiply(interestPortion).divide(totalRepaymentInterest, 6,
                                    java.math.RoundingMode.HALF_UP);
                            interestPortionMoney = Money.of(currency, proportionalInterest);
                        }
                    }

                    // Proportionally distribute capped fee portion
                    if (totalRepaymentFee.compareTo(BigDecimal.ZERO) > 0 && feePortion != null
                            && feePortion.compareTo(BigDecimal.ZERO) > 0) {
                        BigDecimal originalFee = MathUtil.nullToZero(originalMapping.getFeeChargesPortion());
                        if (originalFee.compareTo(BigDecimal.ZERO) > 0) {
                            BigDecimal proportionalFee = originalFee.multiply(feePortion).divide(totalRepaymentFee, 6,
                                    java.math.RoundingMode.HALF_UP);
                            feeChargesPortion = Money.of(currency, proportionalFee);
                        }
                    }

                    // Proportionally distribute capped penalty portion
                    if (totalRepaymentPenalty.compareTo(BigDecimal.ZERO) > 0 && penaltyPortion != null
                            && penaltyPortion.compareTo(BigDecimal.ZERO) > 0) {
                        BigDecimal originalPenalty = MathUtil.nullToZero(originalMapping.getPenaltyChargesPortion());
                        if (originalPenalty.compareTo(BigDecimal.ZERO) > 0) {
                            BigDecimal proportionalPenalty = originalPenalty.multiply(penaltyPortion).divide(totalRepaymentPenalty, 6,
                                    java.math.RoundingMode.HALF_UP);
                            penaltyChargesPortion = Money.of(currency, proportionalPenalty);
                        }
                    }

                    // Only create mapping if the total amount is non-zero to avoid NOT NULL constraint violation
                    Money totalMappingAmount = MathUtil.plus(principalPortion, interestPortionMoney, feeChargesPortion,
                            penaltyChargesPortion);
                    if (totalMappingAmount != null && totalMappingAmount.isGreaterThanZero()) {
                        newMappings.add(LoanTransactionToRepaymentScheduleMapping.createFrom(suspenseReverseTransaction, installment,
                                principalPortion, interestPortionMoney, feeChargesPortion, penaltyChargesPortion));
                    }
                }

                if (!newMappings.isEmpty()) {
                    suspenseReverseTransaction.addLoanTransactionToRepaymentScheduleMappings(newMappings);
                }
            }

            LoanTransaction savedSuspenseReverseTransaction = loanTransactionRepository.save(suspenseReverseTransaction);
            loanTransactionRepository.flush(); // Flush to ensure ID is available for journal entry posting
            loan.addLoanTransaction(savedSuspenseReverseTransaction);

            // Post journal entries for ACCRUAL_SUSPENSE_REVERSE transaction
            journalEntryPoster.postJournalEntriesForLoanTransaction(savedSuspenseReverseTransaction, false, false);
            return savedSuspenseReverseTransaction;
        }
        return null;
    }

    private void handleForeClosureTransactions(final Loan loan, final LoanTransaction repaymentTransaction,
            final ScheduleGeneratorDTO scheduleGeneratorDTO) {
        loan.setLoanSubStatus(LoanSubStatus.FORECLOSED);
        if (repaymentTransaction != null) {
            loanDownPaymentHandlerService.handleRepaymentOrRecoveryOrWaiverTransaction(loan, repaymentTransaction, null,
                    scheduleGeneratorDTO);
        } else {
            // Excess covered the entire foreclosure amount - no foreclosure payment needed.
            // Still reprocess to ensure consistent state.
            reprocessLoanTransactionsService.reprocessTransactions(loan);
        }
    }

    @Override
    public void createAndSaveLoanScheduleArchive(Loan loan) {
        final LoanRescheduleRequest loanRescheduleRequest = null;
        final List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        this.loanScheduleHistoryWritePlatformService.createAndSaveLoanScheduleArchive(installments, loan, loanRescheduleRequest);
    }

    /**
     * Caps an amount to the available balance. Returns zero if amount is null, zero, or available balance is zero.
     */
    private BigDecimal capAmountToAvailable(BigDecimal amount, BigDecimal availableBalance) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        if (availableBalance.compareTo(BigDecimal.ZERO) > 0) {
            return amount.min(availableBalance);
        }
        return BigDecimal.ZERO;
    }

}
