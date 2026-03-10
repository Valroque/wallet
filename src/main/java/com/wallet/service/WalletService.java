package com.wallet.service;

import com.wallet.error.ErrorCode;
import com.wallet.error.WalletException;
import com.wallet.model.Account;
import com.wallet.model.AccountOwner;
import com.wallet.model.AccountStatus;
import com.wallet.model.Transaction;
import com.wallet.model.Transaction.Status;
import com.wallet.model.Transaction.Type;
import com.wallet.repository.port.AccountRepositoryPort;
import com.wallet.repository.port.ReadOnlyAccountRepositoryPort;
import com.wallet.repository.port.ReadOnlyTransactionRepositoryPort;
import com.wallet.repository.port.TransactionRepositoryPort;
import com.wallet.repository.port.UnitOfWork;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Core business logic for the wallet service. Orchestrates all account and transaction
 * operations: account lifecycle (create, status transitions, constraints, owners),
 * balance mutations (credit, debit, hold/commit/void, reversals, bulk), idempotency
 * handling, and periodic hold expiry. Depends only on repository interfaces and the
 * UnitOfWork abstraction to enforce transactional consistency.
 */
public class WalletService {

    private static final Logger log = LoggerFactory.getLogger(WalletService.class);
    private static final long MAX_AMOUNT = 999_999_999_999L;

    private final UnitOfWork unitOfWork;
    private final ReadOnlyAccountRepositoryPort readAccountRepo;
    private final ReadOnlyTransactionRepositoryPort readTxnRepo;
    private final IdempotencyService idempotencyService;

    public WalletService(UnitOfWork unitOfWork,
                         ReadOnlyAccountRepositoryPort readAccountRepo,
                         ReadOnlyTransactionRepositoryPort readTxnRepo,
                         IdempotencyService idempotencyService) {
        this.unitOfWork = unitOfWork;
        this.readAccountRepo = readAccountRepo;
        this.readTxnRepo = readTxnRepo;
        this.idempotencyService = idempotencyService;
    }

    // ==================== Account Operations ====================

    public Single<Account> getAccount(UUID accountId) {
        return readAccountRepo.findById(accountId)
                .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.ACCOUNT_NOT_FOUND)))
                .toSingle()
                .flatMap(account ->
                        readAccountRepo.findOwners(accountId)
                                .map(account::withOwners)
                );
    }

    public Single<Account> createAccount(String clientId, String currency, String primaryUserId,
                                          List<String> secondaryUserIds, Long maxBalance,
                                          long minBalance, boolean allowOverdraft, long overdraftLimit) {
        if (secondaryUserIds != null && secondaryUserIds.size() > 2) {
            return Single.error(new WalletException(ErrorCode.OWNER_LIMIT_EXCEEDED,
                    "Maximum 2 secondary owners allowed"));
        }
        if (minBalance < 0) {
            return Single.error(new WalletException(ErrorCode.INVALID_REQUEST, "min_balance must not be negative"));
        }
        if (overdraftLimit < 0) {
            return Single.error(new WalletException(ErrorCode.INVALID_REQUEST, "overdraft_limit must not be negative"));
        }
        if (maxBalance != null && maxBalance < 0) {
            return Single.error(new WalletException(ErrorCode.INVALID_REQUEST, "max_balance must not be negative"));
        }
        return unitOfWork.execute(repos -> {
            AccountRepositoryPort acctRepo = repos.accounts();
            return acctRepo.create(clientId, currency, maxBalance, minBalance, allowOverdraft, overdraftLimit)
                    .flatMapMaybe(account ->
                            acctRepo.addOwner(account.getId(), primaryUserId, AccountOwner.Role.PRIMARY.name())
                                    .flatMap(ignored -> {
                                        Single<Account> result = Single.just(account);
                                        if (secondaryUserIds != null) {
                                            for (String userId : secondaryUserIds) {
                                                result = result.flatMap(a ->
                                                        acctRepo.addOwner(a.getId(), userId,
                                                                AccountOwner.Role.SECONDARY.name()).map(o -> a));
                                            }
                                        }
                                        return result.flatMap(a ->
                                                acctRepo.findOwners(a.getId())
                                                        .map(a::withOwners));
                                    }).toMaybe()
                    );
        }).toSingle()
        .doOnSuccess(account -> log.info("account_created account_id={} client_id={} currency={}",
                account.getId(), account.getClientId(), account.getCurrency()));
    }

    public Single<Account> updateStatus(UUID accountId, AccountStatus newStatus) {
        return unitOfWork.execute(repos -> {
            AccountRepositoryPort acctRepo = repos.accounts();
            return acctRepo.findByIdForUpdate(accountId)
                    .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.ACCOUNT_NOT_FOUND)))
                    .flatMap(account -> {
                        if (!account.getStatus().canTransitionTo(newStatus)) {
                            return Maybe.<Account>error(new WalletException(ErrorCode.INVALID_STATUS_TRANSITION,
                                    "Cannot transition from " + account.getStatus() + " to " + newStatus));
                        }
                        if (newStatus == AccountStatus.CLOSED) {
                            if (account.getPostedBalance() != 0 || account.getPendingDebit() != 0 || account.getPendingCredit() != 0) {
                                return Maybe.<Account>error(new WalletException(ErrorCode.ACCOUNT_BALANCE_NOT_ZERO));
                            }
                        }
                        return acctRepo.updateStatus(accountId, newStatus.name());
                    });
        }).toSingle()
        .doOnSuccess(account -> log.info("status_changed account_id={} new_status={}",
                accountId, newStatus))
        .doOnError(err -> {
            if (err instanceof WalletException we) {
                log.warn("status_change_rejected account_id={} target_status={} reason={}",
                        accountId, newStatus, we.getCode());
            }
        });
    }

    public Single<Account> updateConstraints(UUID accountId, Long maxBalance, long minBalance,
                                              boolean allowOverdraft, long overdraftLimit) {
        if (minBalance < 0) {
            return Single.error(new WalletException(ErrorCode.INVALID_REQUEST, "min_balance must not be negative"));
        }
        if (overdraftLimit < 0) {
            return Single.error(new WalletException(ErrorCode.INVALID_REQUEST, "overdraft_limit must not be negative"));
        }
        if (maxBalance != null && maxBalance < 0) {
            return Single.error(new WalletException(ErrorCode.INVALID_REQUEST, "max_balance must not be negative"));
        }
        return unitOfWork.<Account>execute(repos -> {
            AccountRepositoryPort acctRepo = repos.accounts();
            return acctRepo.findByIdForUpdate(accountId)
                    .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.ACCOUNT_NOT_FOUND)))
                    .flatMap(account -> {
                        if (maxBalance != null && account.getPostedBalance() > maxBalance) {
                            return Maybe.<Account>error(new WalletException(ErrorCode.CONSTRAINT_CONFLICTS_WITH_BALANCE,
                                    "Current balance " + account.getPostedBalance() +
                                            " exceeds new max_balance " + maxBalance));
                        }
                        long effectiveFloor = allowOverdraft ? -overdraftLimit : minBalance;
                        if (account.getAvailableBalance() < effectiveFloor) {
                            return Maybe.<Account>error(new WalletException(ErrorCode.CONSTRAINT_CONFLICTS_WITH_BALANCE,
                                    "Current available balance " + account.getAvailableBalance() +
                                            " is below new floor " + effectiveFloor));
                        }
                        return acctRepo.updateConstraints(accountId, maxBalance, minBalance,
                                allowOverdraft, overdraftLimit);
                    });
        }).toSingle()
        .doOnSuccess(a -> log.info("constraints_updated account_id={} max_balance={} min_balance={} allow_overdraft={} overdraft_limit={}",
                accountId, maxBalance, minBalance, allowOverdraft, overdraftLimit))
        .doOnError(err -> {
            if (err instanceof WalletException we) {
                log.warn("constraints_update_rejected account_id={} reason={}", accountId, we.getCode());
            }
        });
    }

    public Single<List<Transaction>> listTransactions(UUID accountId, int limit, int offset) {
        return readAccountRepo.findById(accountId)
                .switchIfEmpty(Maybe.<Account>error(new WalletException(ErrorCode.ACCOUNT_NOT_FOUND)))
                .toSingle()
                .flatMap(account -> readTxnRepo.listByAccountId(accountId, limit, offset));
    }

    public Single<AccountOwner> addSecondaryOwner(UUID accountId, String userId) {
        return unitOfWork.execute(repos -> {
            AccountRepositoryPort acctRepo = repos.accounts();
            return acctRepo.findByIdForUpdate(accountId)
                    .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.ACCOUNT_NOT_FOUND)))
                    .flatMap(account ->
                            acctRepo.countSecondaryOwners(accountId)
                                    .flatMapMaybe(count -> {
                                        if (count >= 2) {
                                            return Maybe.<AccountOwner>error(
                                                    new WalletException(ErrorCode.OWNER_LIMIT_EXCEEDED));
                                        }
                                        return acctRepo.addOwner(accountId, userId,
                                                AccountOwner.Role.SECONDARY.name()).toMaybe();
                                    })
                    );
        }).toSingle()
        .doOnSuccess(owner -> log.info("owner_added account_id={} user_id={} role={}",
                accountId, userId, AccountOwner.Role.SECONDARY))
        .doOnError(err -> {
            if (err instanceof WalletException we) {
                log.warn("add_owner_rejected account_id={} user_id={} reason={}", accountId, userId, we.getCode());
            }
        });
    }

    public Completable removeSecondaryOwner(UUID accountId, String userId) {
        return unitOfWork.<AccountOwner>execute(repos -> {
            AccountRepositoryPort acctRepo = repos.accounts();
            return acctRepo.findOwner(accountId, userId)
                    .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.OWNER_NOT_FOUND)))
                    .flatMap(owner -> {
                        if (owner.getRole() == AccountOwner.Role.PRIMARY) {
                            return Maybe.<AccountOwner>error(new WalletException(ErrorCode.CANNOT_REMOVE_PRIMARY_OWNER));
                        }
                        return acctRepo.removeOwner(accountId, userId)
                                .andThen(Maybe.just(owner));
                    });
        }).doOnSuccess(owner -> log.info("owner_removed account_id={} user_id={}",
                accountId, userId))
        .doOnError(err -> {
            if (err instanceof WalletException we) {
                log.warn("remove_owner_rejected account_id={} user_id={} reason={}", accountId, userId, we.getCode());
            }
        })
                .ignoreElement();
    }

    // ==================== Direct Credit/Debit ====================

    private <T> Single<T> validateAmount(long amount, Single<T> next) {
        if (amount <= 0) {
            return Single.error(new WalletException(ErrorCode.INVALID_REQUEST, "Amount must be positive"));
        }
        if (amount > MAX_AMOUNT) {
            return Single.error(new WalletException(ErrorCode.AMOUNT_TOO_LARGE,
                    "Amount " + amount + " exceeds maximum " + MAX_AMOUNT));
        }
        return next;
    }

    public Single<Transaction> credit(UUID accountId, String clientId, String transactionId,
                                       long amount, String currency, JsonObject metadata) {
        return validateAmount(amount, Single.defer(() -> {
            JsonObject params = new JsonObject()
                .put("account_id", accountId.toString())
                .put("amount", amount)
                .put("currency", currency)
                .put("type", "CREDIT");
            return withIdempotency(clientId, transactionId, params,
                unitOfWork.<Transaction>execute(repos -> {
                    AccountRepositoryPort acctRepo = repos.accounts();
                    TransactionRepositoryPort txnRepo = repos.transactions();
                    return acctRepo.creditBalance(accountId, amount, currency)
                            .switchIfEmpty(resolveCreditFailure(acctRepo, accountId, amount, currency))
                            .flatMap(account -> buildAndInsertTxn(txnRepo, account, clientId, transactionId,
                                    Type.CREDIT, Status.COMMITTED, amount, currency,
                                    account.getPostedBalance(), null, null, null, metadata).toMaybe());
                }).toSingle()
            );
        })).onErrorResumeNext(err -> handleIdempotency(err, clientId, transactionId))
        .doOnError(err -> {
            if (err instanceof WalletException we && we.getCode() != ErrorCode.DUPLICATE_TRANSACTION) {
                log.warn("credit_rejected account_id={} client_id={} amount={} reason={}",
                        accountId, clientId, amount, we.getCode());
            }
        });
    }

    public Single<Transaction> debit(UUID accountId, String clientId, String transactionId,
                                      long amount, String currency, JsonObject metadata) {
        return validateAmount(amount, Single.defer(() -> {
            JsonObject params = new JsonObject()
                .put("account_id", accountId.toString())
                .put("amount", amount)
                .put("currency", currency)
                .put("type", "DEBIT");
            return withIdempotency(clientId, transactionId, params,
                unitOfWork.<Transaction>execute(repos -> {
                    AccountRepositoryPort acctRepo = repos.accounts();
                    TransactionRepositoryPort txnRepo = repos.transactions();
                    return acctRepo.debitBalance(accountId, amount, currency)
                            .switchIfEmpty(resolveDebitFailure(acctRepo, accountId, amount, currency))
                            .flatMap(account -> buildAndInsertTxn(txnRepo, account, clientId, transactionId,
                                    Type.DEBIT, Status.COMMITTED, amount, currency,
                                    account.getPostedBalance(), null, null, null, metadata).toMaybe());
                }).toSingle()
            );
        })).onErrorResumeNext(err -> handleIdempotency(err, clientId, transactionId))
        .doOnError(err -> {
            if (err instanceof WalletException we && we.getCode() != ErrorCode.DUPLICATE_TRANSACTION) {
                log.warn("debit_rejected account_id={} client_id={} amount={} reason={}",
                        accountId, clientId, amount, we.getCode());
            }
        });
    }

    // ==================== Hold Operations ====================

    public Single<Transaction> createHold(UUID accountId, String clientId, String transactionId,
                                           Type type, long amount, String currency,
                                           OffsetDateTime expiresAt, JsonObject metadata) {
        return validateAmount(amount, Single.defer(() -> {
            JsonObject params = new JsonObject()
                .put("account_id", accountId.toString())
                .put("amount", amount)
                .put("currency", currency)
                .put("type", type.name())
                .put("expires_at", expiresAt != null ? expiresAt.toString() : null);
            return withIdempotency(clientId, transactionId, params,
                unitOfWork.<Transaction>execute(repos -> {
                    AccountRepositoryPort acctRepo = repos.accounts();
                    TransactionRepositoryPort txnRepo = repos.transactions();
                    Maybe<Account> holdResult;
                    if (type == Type.DEBIT) {
                        holdResult = acctRepo.holdDebit(accountId, amount, currency)
                                .switchIfEmpty(resolveDebitFailure(acctRepo, accountId, amount, currency));
                    } else {
                        holdResult = acctRepo.holdCredit(accountId, amount, currency)
                                .switchIfEmpty(resolveCreditFailure(acctRepo, accountId, amount, currency));
                    }
                    return holdResult.flatMap(account ->
                            buildAndInsertTxn(txnRepo, account, clientId, transactionId,
                                    type, Status.PENDING, amount, currency,
                                    null, null, amount, expiresAt, metadata).toMaybe()
                    );
                }).toSingle()
            );
        })).onErrorResumeNext(err -> handleIdempotency(err, clientId, transactionId))
        .doOnError(err -> {
            if (err instanceof WalletException we && we.getCode() != ErrorCode.DUPLICATE_TRANSACTION) {
                log.warn("hold_rejected account_id={} client_id={} type={} amount={} reason={}",
                        accountId, clientId, type, amount, we.getCode());
            }
        });
    }

    public Single<Transaction> commitHold(UUID holdTxnId, Long commitAmount) {
        if (commitAmount != null && commitAmount <= 0) {
            return Single.error(new WalletException(ErrorCode.INVALID_REQUEST, "Commit amount must be positive"));
        }
        return unitOfWork.execute(repos -> {
            AccountRepositoryPort acctRepo = repos.accounts();
            TransactionRepositoryPort txnRepo = repos.transactions();
            return txnRepo.findByIdForUpdate(holdTxnId)
                    .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.TRANSACTION_NOT_FOUND)))
                    .flatMap(hold -> {
                        if (hold.getStatus() != Status.PENDING) {
                            return Maybe.<Transaction>error(new WalletException(ErrorCode.HOLD_NOT_PENDING,
                                    "Hold is in status " + hold.getStatus()));
                        }
                        // Note: uses JVM clock as approximation. Expiry is purely application-enforced;
                        // there is no DB-level trigger preventing status changes on expired holds.
                        if (hold.getExpiresAt() != null && hold.getExpiresAt().isBefore(OffsetDateTime.now())) {
                            return Maybe.<Transaction>error(new WalletException(ErrorCode.HOLD_EXPIRED));
                        }
                        long effectiveAmount = commitAmount != null ? commitAmount : hold.getAmount();
                        long originalHoldAmount = hold.getOriginalHoldAmount() != null
                                ? hold.getOriginalHoldAmount() : hold.getAmount();
                        if (effectiveAmount > originalHoldAmount) {
                            return Maybe.<Transaction>error(new WalletException(ErrorCode.COMMIT_EXCEEDS_HOLD,
                                    "Commit amount " + effectiveAmount + " exceeds hold amount " + originalHoldAmount));
                        }

                        Maybe<Account> accountUpdate;
                        if (hold.getType() == Type.DEBIT) {
                            accountUpdate = acctRepo.commitDebitHold(hold.getAccountId(),
                                    effectiveAmount, originalHoldAmount);
                        } else {
                            accountUpdate = acctRepo.commitCreditHold(hold.getAccountId(),
                                    effectiveAmount, originalHoldAmount);
                        }

                        return accountUpdate
                                .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.ACCOUNT_NOT_ACTIVE,
                                        "Account status does not allow this commit")))
                                .flatMap(account ->
                                        txnRepo.updateStatus(holdTxnId, Status.COMMITTED,
                                                        effectiveAmount, account.getPostedBalance())
                                                .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.HOLD_NOT_PENDING)))
                                .doOnSuccess(t -> log.info("hold_committed txn_id={} account_id={} amount={} balance_after={}",
                                        t.getId(), t.getAccountId(), t.getAmount(), t.getPostedBalanceAfter()))
                                );
                    });
        }).toSingle()
        .doOnError(err -> {
            if (err instanceof WalletException we) {
                log.warn("commit_rejected txn_id={} reason={}", holdTxnId, we.getCode());
            }
        });
    }

    public Single<Transaction> voidHold(UUID holdTxnId) {
        return unitOfWork.execute(repos -> {
            AccountRepositoryPort acctRepo = repos.accounts();
            TransactionRepositoryPort txnRepo = repos.transactions();
            return txnRepo.findByIdForUpdate(holdTxnId)
                    .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.TRANSACTION_NOT_FOUND)))
                    .flatMap(hold -> {
                        if (hold.getStatus() != Status.PENDING) {
                            return Maybe.<Transaction>error(new WalletException(ErrorCode.HOLD_NOT_PENDING,
                                    "Hold is in status " + hold.getStatus()));
                        }
                        long holdAmount = hold.getOriginalHoldAmount() != null
                                ? hold.getOriginalHoldAmount() : hold.getAmount();

                        Maybe<Account> accountUpdate;
                        if (hold.getType() == Type.DEBIT) {
                            accountUpdate = acctRepo.voidDebitHold(hold.getAccountId(), holdAmount);
                        } else {
                            accountUpdate = acctRepo.voidCreditHold(hold.getAccountId(), holdAmount);
                        }

                        return accountUpdate.flatMap(account ->
                                txnRepo.updateStatus(holdTxnId, Status.VOIDED, hold.getAmount(), null)
                                        .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.HOLD_NOT_PENDING)))
                                        .doOnSuccess(t -> log.info("hold_voided txn_id={} account_id={} amount={}",
                                                t.getId(), t.getAccountId(), t.getAmount()))
                        );
                    });
        }).toSingle()
        .doOnError(err -> {
            if (err instanceof WalletException we) {
                log.warn("void_rejected txn_id={} reason={}", holdTxnId, we.getCode());
            }
        });
    }

    // ==================== Reversals ====================

    public Single<Transaction> reverse(UUID originalTxnId, String clientId, String transactionId,
                                        Long reversalAmount, JsonObject metadata) {
        JsonObject params = new JsonObject()
            .put("original_txn_id", originalTxnId.toString())
            .put("reversal_amount", reversalAmount)
            .put("type", "REVERSAL");
        return withIdempotency(clientId, transactionId, params,
            unitOfWork.<Transaction>execute(repos -> {
                AccountRepositoryPort acctRepo = repos.accounts();
                TransactionRepositoryPort txnRepo = repos.transactions();
                return txnRepo.findByIdForUpdate(originalTxnId)
                        .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.TRANSACTION_NOT_FOUND)))
                        .flatMap(original -> {
                            if (original.getReversalOf() != null) {
                                return Maybe.<Transaction>error(new WalletException(ErrorCode.CANNOT_REVERSE_REVERSAL));
                            }
                            if (original.getStatus() != Status.COMMITTED) {
                                return Maybe.<Transaction>error(new WalletException(ErrorCode.CANNOT_REVERSE_PENDING,
                                        "Transaction status is " + original.getStatus()));
                            }

                            long effectiveAmount = reversalAmount != null ? reversalAmount : original.getAmount();

                            return txnRepo.sumReversalAmounts(originalTxnId)
                                    .flatMapMaybe(alreadyReversed -> {
                                        long remaining = original.getAmount() - alreadyReversed;
                                        if (effectiveAmount > remaining) {
                                            return Maybe.<Transaction>error(new WalletException(
                                                    ErrorCode.REVERSAL_EXCEEDS_ORIGINAL,
                                                    "Reversal amount " + effectiveAmount +
                                                            " exceeds remaining reversible amount " + remaining));
                                        }

                                        Type reversalType = original.getType() == Type.CREDIT ? Type.DEBIT : Type.CREDIT;

                                        Maybe<Account> balanceUpdate;
                                        if (reversalType == Type.CREDIT) {
                                            balanceUpdate = acctRepo.creditBalance(original.getAccountId(),
                                                    effectiveAmount, original.getCurrency())
                                                    .switchIfEmpty(resolveReversalFailure(acctRepo, original, reversalType));
                                        } else {
                                            balanceUpdate = acctRepo.debitBalance(original.getAccountId(),
                                                    effectiveAmount, original.getCurrency())
                                                    .switchIfEmpty(resolveReversalFailure(acctRepo, original, reversalType));
                                        }

                                        return balanceUpdate.flatMap(account ->
                                                buildAndInsertTxn(txnRepo, account, clientId, transactionId,
                                                        reversalType, Status.COMMITTED, effectiveAmount,
                                                        original.getCurrency(), account.getPostedBalance(),
                                                        originalTxnId, null, null, metadata).toMaybe()
                                        );
                                    });
                        });
            }).toSingle()
        ).onErrorResumeNext(err -> handleIdempotency(err, clientId, transactionId))
        .doOnError(err -> {
            if (err instanceof WalletException we && we.getCode() != ErrorCode.DUPLICATE_TRANSACTION) {
                log.warn("reversal_rejected original_txn_id={} client_id={} reason={}",
                        originalTxnId, clientId, we.getCode());
            }
        });
    }

    // ==================== Bulk Operations ====================

    public Single<List<Transaction>> bulkTransact(List<BulkEntry> entries) {
        for (int i = 0; i < entries.size(); i++) {
            BulkEntry e = entries.get(i);
            if (e.amount <= 0) {
                return Single.error(new WalletException(ErrorCode.INVALID_REQUEST,
                        "Amount must be positive at entry index " + i));
            }
            if (e.amount > MAX_AMOUNT) {
                return Single.error(new WalletException(ErrorCode.AMOUNT_TOO_LARGE,
                        "Amount exceeds maximum at entry index " + i));
            }
        }
        return unitOfWork.execute(repos -> {
            AccountRepositoryPort acctRepo = repos.accounts();
            TransactionRepositoryPort txnRepo = repos.transactions();
            Single<List<Transaction>> chain = Single.just(new ArrayList<>());

            for (int i = 0; i < entries.size(); i++) {
                final int index = i;
                final BulkEntry entry = entries.get(i);
                chain = chain.flatMap(results -> {
                    Single<Transaction> op;
                    if (entry.type == Type.CREDIT) {
                        op = creditInTxn(acctRepo, txnRepo, entry);
                    } else {
                        op = debitInTxn(acctRepo, txnRepo, entry);
                    }
                    return op
                            .onErrorResumeNext(err -> {
                                if (isDuplicateTransaction(err)) {
                                    return txnRepo.findByClientAndTxnId(entry.clientId, entry.transactionId)
                                            .switchIfEmpty(Maybe.error(err))
                                            .toSingle();
                                }
                                return Single.error(new WalletException(ErrorCode.BATCH_ENTRY_FAILED,
                                        "Batch failed at entry index " + index + ": " + err.getMessage()));
                            })
                            .map(txn -> { results.add(txn); return results; });
                });
            }

            return chain.flatMapMaybe(Maybe::just);
        }).toSingle()
        .doOnSuccess(txns -> log.info("bulk_completed count={}", txns.size()))
        .doOnError(err -> {
            if (err instanceof WalletException we) {
                log.warn("bulk_rejected count={} reason={}", entries.size(), we.getCode());
            }
        });
    }

    private Single<Transaction> creditInTxn(AccountRepositoryPort acctRepo, TransactionRepositoryPort txnRepo,
                                            BulkEntry entry) {
        return acctRepo.creditBalance(entry.accountId, entry.amount, entry.currency)
                .switchIfEmpty(resolveCreditFailure(acctRepo, entry.accountId, entry.amount, entry.currency))
                .toSingle()
                .flatMap(account -> buildAndInsertTxn(txnRepo, account, entry.clientId, entry.transactionId,
                        Type.CREDIT, Status.COMMITTED, entry.amount, entry.currency,
                        account.getPostedBalance(), null, null, null, entry.metadata));
    }

    private Single<Transaction> debitInTxn(AccountRepositoryPort acctRepo, TransactionRepositoryPort txnRepo,
                                           BulkEntry entry) {
        return acctRepo.debitBalance(entry.accountId, entry.amount, entry.currency)
                .switchIfEmpty(resolveDebitFailure(acctRepo, entry.accountId, entry.amount, entry.currency))
                .toSingle()
                .flatMap(account -> buildAndInsertTxn(txnRepo, account, entry.clientId, entry.transactionId,
                        Type.DEBIT, Status.COMMITTED, entry.amount, entry.currency,
                        account.getPostedBalance(), null, null, null, entry.metadata));
    }

    // ==================== Hold Expiry ====================

    public Completable processExpiredHolds() {
        return readTxnRepo.findExpiredHolds(100)
                .flatMapCompletable(holds -> {
                    Completable chain = Completable.complete();
                    for (Transaction hold : holds) {
                        chain = chain.andThen(expireSingleHold(hold));
                    }
                    return chain;
                });
    }

    private Completable expireSingleHold(Transaction hold) {
        return unitOfWork.<Transaction>execute(repos -> {
            AccountRepositoryPort acctRepo = repos.accounts();
            TransactionRepositoryPort txnRepo = repos.transactions();

            // Mark expired FIRST — only succeeds if still PENDING.
            // This prevents a race where the hold was committed/voided between
            // the initial findExpiredHolds read and this UoW execution.
            return txnRepo.markExpired(hold.getId())
                    .flatMap(expired -> {
                        long holdAmount = expired.getOriginalHoldAmount() != null
                                ? expired.getOriginalHoldAmount() : expired.getAmount();

                        Maybe<Account> voidOp;
                        if (expired.getType() == Type.DEBIT) {
                            voidOp = acctRepo.voidDebitHold(expired.getAccountId(), holdAmount);
                        } else {
                            voidOp = acctRepo.voidCreditHold(expired.getAccountId(), holdAmount);
                        }
                        return voidOp.map(account -> expired)
                                .doOnSuccess(t -> log.info("hold_expired txn_id={} account_id={} amount={}",
                                        t.getId(), t.getAccountId(), t.getAmount()));
                    });
        }).ignoreElement()
                .onErrorComplete(err -> {
                    log.warn("Failed to expire hold {}: {}", hold.getId(), err.getMessage());
                    return true;
                });
    }

    // ==================== Error Resolution ====================

    private Maybe<Account> resolveCreditFailure(AccountRepositoryPort acctRepo, UUID accountId,
                                                long amount, String currency) {
        return acctRepo.findById(accountId)
                .flatMap(existing -> {
                    if (!existing.getCurrency().equals(currency)) {
                        return Maybe.<Account>error(new WalletException(ErrorCode.CURRENCY_MISMATCH));
                    }
                    if (!existing.getStatus().allowsCredit()) {
                        return Maybe.<Account>error(new WalletException(ErrorCode.ACCOUNT_NOT_ACTIVE,
                                "Account status " + existing.getStatus() + " does not allow credits"));
                    }
                    if (existing.getMaxBalance() != null &&
                            existing.getPostedBalance() + amount > existing.getMaxBalance()) {
                        return Maybe.<Account>error(new WalletException(ErrorCode.MAX_BALANCE_EXCEEDED,
                                "Credit would exceed max_balance of " + existing.getMaxBalance() +
                                        " (current: " + existing.getPostedBalance() + ", credit: " + amount + ")"));
                    }
                    return Maybe.<Account>error(new WalletException(ErrorCode.ACCOUNT_NOT_FOUND,
                            "Unexpected state: account exists but credit update failed"));
                })
                .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.ACCOUNT_NOT_FOUND)));
    }

    private Maybe<Account> resolveDebitFailure(AccountRepositoryPort acctRepo, UUID accountId,
                                               long amount, String currency) {
        return acctRepo.findById(accountId)
                .flatMap(existing -> {
                    if (!existing.getCurrency().equals(currency)) {
                        return Maybe.<Account>error(new WalletException(ErrorCode.CURRENCY_MISMATCH));
                    }
                    if (!existing.getStatus().allowsDebit()) {
                        return Maybe.<Account>error(new WalletException(ErrorCode.ACCOUNT_NOT_ACTIVE,
                                "Account status " + existing.getStatus() + " does not allow debits"));
                    }
                    long availableBalance = existing.getAvailableBalance();
                    long floor = existing.getEffectiveFloor();
                    if (availableBalance - amount < floor) {
                        if (existing.isAllowOverdraft()) {
                            return Maybe.<Account>error(new WalletException(ErrorCode.OVERDRAFT_LIMIT_EXCEEDED,
                                    "Debit would exceed overdraft limit (available: " + availableBalance +
                                            ", debit: " + amount + ", limit: -" + existing.getOverdraftLimit() + ")"));
                        }
                        if (existing.getMinBalance() > 0) {
                            return Maybe.<Account>error(new WalletException(ErrorCode.MIN_BALANCE_VIOLATED,
                                    "Debit would bring balance below min_balance of " + existing.getMinBalance() +
                                            " (available: " + availableBalance + ", debit: " + amount + ")"));
                        }
                        return Maybe.<Account>error(new WalletException(ErrorCode.INSUFFICIENT_FUNDS,
                                "Insufficient funds (available: " + availableBalance + ", debit: " + amount + ")"));
                    }
                    return Maybe.<Account>error(new WalletException(ErrorCode.INSUFFICIENT_FUNDS));
                })
                .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.ACCOUNT_NOT_FOUND)));
    }

    private Maybe<Account> resolveReversalFailure(AccountRepositoryPort acctRepo, Transaction original,
                                                  Type reversalType) {
        return acctRepo.findById(original.getAccountId())
                .flatMap(existing -> {
                    if (reversalType == Type.CREDIT && !existing.getStatus().allowsCredit()) {
                        return Maybe.<Account>error(new WalletException(ErrorCode.ACCOUNT_NOT_ACTIVE,
                                "Account status " + existing.getStatus() + " does not allow credits"));
                    }
                    if (reversalType == Type.DEBIT && !existing.getStatus().allowsDebit()) {
                        return Maybe.<Account>error(new WalletException(ErrorCode.ACCOUNT_NOT_ACTIVE,
                                "Account status " + existing.getStatus() + " does not allow debits"));
                    }
                    return Maybe.<Account>error(new WalletException(ErrorCode.INSUFFICIENT_FUNDS));
                })
                .switchIfEmpty(Maybe.error(new WalletException(ErrorCode.ACCOUNT_NOT_FOUND)));
    }

    // ==================== Helpers ====================

    private Single<Transaction> buildAndInsertTxn(TransactionRepositoryPort txnRepo, Account account,
                                                    String clientId, String transactionId,
                                                    Type type, Status status, long amount,
                                                    String currency, Long postedBalanceAfter,
                                                    UUID reversalOf, Long originalHoldAmount,
                                                    OffsetDateTime expiresAt, JsonObject metadata) {
        Transaction txn = new Transaction(
                null, account.getId(), clientId, transactionId,
                type, status, amount, currency, postedBalanceAfter,
                reversalOf, originalHoldAmount, expiresAt, metadata,
                null, null);
        return txnRepo.insert(txn)
                .doOnSuccess(saved -> log.info("txn account_id={} txn_id={} type={} status={} amount={} balance_after={}",
                        saved.getAccountId(), saved.getTransactionId(), saved.getType(),
                        saved.getStatus(), saved.getAmount(), saved.getPostedBalanceAfter()));
    }

    private Single<Transaction> withIdempotency(String clientId, String transactionId,
            JsonObject requestParams, Single<Transaction> operation) {
        String requestHash = IdempotencyService.hashRequest(requestParams);
        return idempotencyService.check(clientId, transactionId, requestHash)
            .flatMapSingle(responseId ->
                // Key exists with matching hash and has a response - return cached transaction
                readTxnRepo.findById(responseId)
                    .switchIfEmpty(Maybe.<Transaction>error(new WalletException(ErrorCode.TRANSACTION_NOT_FOUND)))
                    .toSingle()
            )
            .switchIfEmpty(Single.defer(() ->
                // No cached response - record key and proceed
                idempotencyService.record(clientId, transactionId, requestHash)
                    .flatMap(recorded -> operation)
                    .flatMap(txn ->
                        idempotencyService.setResponseId(clientId, transactionId, txn.getId())
                            .andThen(Single.just(txn))
                            .onErrorReturnItem(txn) // Don't fail the whole op if setResponseId fails
                    )
            ));
    }

    private Single<Transaction> handleIdempotency(Throwable err, String clientId, String transactionId) {
        if (isDuplicateTransaction(err)) {
            log.info("Idempotent hit for client_id={}, transaction_id={}", clientId, transactionId);
            return readTxnRepo.findByClientAndTxnId(clientId, transactionId)
                    .switchIfEmpty(Maybe.error(err))
                    .toSingle();
        }
        return Single.error(err);
    }

    private boolean isDuplicateTransaction(Throwable err) {
        return err instanceof WalletException we && we.getCode() == ErrorCode.DUPLICATE_TRANSACTION;
    }

    // ==================== Bulk Entry DTO ====================

    public static class BulkEntry {
        public final UUID accountId;
        public final String clientId;
        public final String transactionId;
        public final Type type;
        public final long amount;
        public final String currency;
        public final JsonObject metadata;

        public BulkEntry(UUID accountId, String clientId, String transactionId,
                         Type type, long amount, String currency, JsonObject metadata) {
            this.accountId = accountId;
            this.clientId = clientId;
            this.transactionId = transactionId;
            this.type = type;
            this.amount = amount;
            this.currency = currency;
            this.metadata = metadata;
        }
    }
}
