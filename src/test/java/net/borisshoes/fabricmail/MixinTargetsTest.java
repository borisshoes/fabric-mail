package net.borisshoes.fabricmail;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class MixinTargetsTest {
   @Test
   void playerListMixinApplies() throws ClassNotFoundException{
      // Loading a target class applies the mod's mixins to it, and with defaultRequire = 1 an injection whose target
      // method no longer exists throws here instead of when the first player joins
      Class<?> playerList = Class.forName("net.minecraft.server.players.PlayerList", false, MixinTargetsTest.class.getClassLoader());
      // The merged handler method shows the mixin was applied at all
      assertTrue(Arrays.stream(playerList.getDeclaredMethods()).anyMatch(method -> method.getName().contains("onPlayerJoin")));
   }
}
