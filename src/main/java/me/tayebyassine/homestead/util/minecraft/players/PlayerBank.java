package me.tayebyassine.homestead.util.minecraft.players;

import me.tayebyassine.homestead.Homestead;
import org.bukkit.OfflinePlayer;

public final class PlayerBank {
    private PlayerBank() {
    }

    public static double get(OfflinePlayer player) {
        if (!Homestead.VAULT.isEconomyReady()) {
            return 0.0;
        }

        return Homestead.VAULT.getEconomy().getBalance(player);
    }

    public static boolean has(OfflinePlayer player, double amount) {
        return get(player) >= amount;
    }

    public static void deposit(OfflinePlayer player, double amount) {
        tryDeposit(player, amount);
    }

    public static boolean tryDeposit(OfflinePlayer player, double amount) {
        if (!Double.isFinite(amount) || amount <= 0 || !Homestead.VAULT.isEconomyReady()) {
            return false;
        }

        return Homestead.VAULT.getEconomy().deposit(player, amount);
    }

    public static void withdraw(OfflinePlayer player, double amount) {
        tryWithdraw(player, amount);
    }

    public static boolean tryWithdraw(OfflinePlayer player, double amount) {
        if (!Double.isFinite(amount) || amount <= 0 || !Homestead.VAULT.isEconomyReady()) {
            return false;
        }

        return Homestead.VAULT.getEconomy().withdraw(player, amount);
    }
}
