package de.waterdu.atlantis.mod.impl.impactor;

import de.waterdu.atlantis.mod.proxy.delegate.EconomyDelegate.Transaction;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.impactdev.impactor.api.economy.EconomyService;
import net.impactdev.impactor.api.economy.accounts.Account;
import net.impactdev.impactor.api.economy.transactions.EconomyTransaction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests {@link ImpactorProxy} with an Impactor account that takes every amount, as Impactor does for a negative one.
 */
class ImpactorProxyTest {

    private static final BigDecimal NEGATIVE = new BigDecimal("-0.5");

    private final Account account = mock(Account.class);
    private final PlayerReference player = mock(PlayerReference.class);

    /**
     * Checks that a withdrawal of a negative amount fails and does not reach the account.
     */
    @Test
    void aNegativeWithdrawalIsRefused() {
        var result = this.withService(proxy -> proxy.withdraw(this.player, NEGATIVE));

        assertThat(result).isInstanceOf(Transaction.Result.Failure.class);
        assertThat(result.transactions()).isEmpty();
        verify(this.account, never()).withdraw(any());
    }

    /**
     * Checks that a deposit of a negative amount fails and does not reach the account.
     */
    @Test
    void aNegativeDepositIsRefused() {
        var result = this.withService(proxy -> proxy.deposit(this.player, NEGATIVE));

        assertThat(result).isInstanceOf(Transaction.Result.Failure.class);
        assertThat(result.transactions()).isEmpty();
        verify(this.account, never()).deposit(any());
    }

    /**
     * Checks that zero and positive amounts still reach the account, and that the result records the change.
     */
    @Test
    void otherAmountsReachTheAccount() {
        for (var amount : new BigDecimal[]{BigDecimal.ZERO, BigDecimal.TEN}) {
            assertThat(this.withService(proxy -> proxy.withdraw(this.player, amount)).transactions()).containsExactly(new Transaction(this.player, amount.negate()));
            assertThat(this.withService(proxy -> proxy.deposit(this.player, amount)).transactions()).containsExactly(new Transaction(this.player, amount));
        }
    }

    /**
     * Runs an economy operation with an economy service that gives {@link #account} for each player.
     *
     * @param operation the operation
     * @return the result of the operation
     */
    private Transaction.Result withService(Function<ImpactorProxy, CompletableFuture<Transaction.Result>> operation) {
        var service = mock(EconomyService.class);
        when(this.player.uuid()).thenReturn(new UUID(0, 1));
        when(service.account(any(UUID.class))).thenReturn(CompletableFuture.completedFuture(this.account));
        when(this.account.withdraw(any())).thenAnswer(invocation -> ImpactorProxyTest.success(invocation.getArgument(0)));
        when(this.account.deposit(any())).thenAnswer(invocation -> ImpactorProxyTest.success(invocation.getArgument(0)));
        try (var services = mockStatic(EconomyService.class)) {
            services.when(EconomyService::instance).thenReturn(service);
            return operation.apply(new ImpactorProxy()).join();
        }
    }

    /**
     * @param amount the amount of the transaction
     * @return a successful Impactor transaction
     */
    private static EconomyTransaction success(BigDecimal amount) {
        var transaction = mock(EconomyTransaction.class);
        when(transaction.successful()).thenReturn(true);
        when(transaction.amount()).thenReturn(amount);
        return transaction;
    }
}
