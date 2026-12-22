package de.waterdu.atlantis.mod.impl.vault;

import de.waterdu.atlantis.mod.proxy.delegate.EconomyDelegate.Transaction;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.util.entity.PlayerReference;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Tests that {@link VaultProxy} refuses an amount before it looks for the economy. No server runs in these tests, so a
 * call that reaches the economy completes exceptionally.
 */
@ExtendWith(AtlantisTestEnvironment.class)
class VaultProxyTest {

    private final VaultProxy economy = new VaultProxy();
    private final PlayerReference player = mock(PlayerReference.class);

    /**
     * Checks that a withdrawal and a deposit of the amount fail without a call to the economy.
     *
     * @param amount a negative amount, or one that is infinite as a {@code double}
     */
    @ParameterizedTest
    @ValueSource(strings = {"-1", "-0.01", "-1e400", "1e400"})
    void anAmountThatVaultCannotTakeIsRefused(String amount) {
        var value = new BigDecimal(amount);

        assertThat(this.economy.withdraw(this.player, value)).isCompletedWithValueMatching(result -> result instanceof Transaction.Result.Failure);
        assertThat(this.economy.deposit(this.player, value)).isCompletedWithValueMatching(result -> result instanceof Transaction.Result.Failure);
    }

    /**
     * Checks that other amounts reach the economy.
     *
     * @param amount an amount that Vault can take
     */
    @ParameterizedTest
    @ValueSource(strings = {"0", "0.01", "1e300"})
    void otherAmountsReachTheEconomy(String amount) {
        var value = new BigDecimal(amount);

        assertThat(this.economy.withdraw(this.player, value)).isCompletedExceptionally();
        assertThat(this.economy.deposit(this.player, value)).isCompletedExceptionally();
    }
}
