package net.borisshoes.fabricmail;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MailMessageTest {
   private static final NameAndId ALICE = new NameAndId(UUID.fromString("3f2a9c1e-5b7d-4e8f-a0b1-c2d3e4f5a6b7"), "Alice");
   private static final UUID BOB = UUID.fromString("8e7d6c5b-4a39-4281-9f0e-1d2c3b4a5968");
   private static HolderLookup.Provider registries;

   @BeforeAll
   static void bootstrap(){
      // Parcels are real item stacks, which need their default components bound
      TestBootstrap.init();
      registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
   }

   private static CompoundTag encode(ItemStack stack){
      return (CompoundTag) ItemStack.CODEC.encodeStart(RegistryOps.create(NbtOps.INSTANCE, registries), stack).getOrThrow();
   }

   /** Spells out a component with its translation keys in braces, as the test environment has no translations for them. */
   private static String describe(Component component){
      StringBuilder text = new StringBuilder();
      if(component.getContents() instanceof PlainTextContents plain){
         text.append(plain.text());
      }else if(component.getContents() instanceof TranslatableContents translatable){
         text.append('{').append(translatable.getKey()).append('}');
      }
      for(Component sibling : component.getSiblings()){
         text.append(describe(sibling));
      }
      return text.toString();
   }

   private static String timeDiff(long millisSinceSent){
      MailMessage mail = new MailMessage(ALICE, "Bob", BOB, "Hi", UUID.randomUUID(), 1_000_000L, new CompoundTag());
      TranslatableContents sentAgo = assertInstanceOf(TranslatableContents.class, mail.getTimeDiff(1_000_000L + millisSinceSent).getContents());
      assertEquals("text.fabricmail.time_diff", sentAgo.getKey());
      return describe((Component) sentAgo.getArgs()[0]);
   }

   @Test
   void parcelIsHandedOutOnlyOnce(){
      ItemStack parcel = new ItemStack(Items.DIAMOND, 12);
      parcel.set(DataComponents.CUSTOM_NAME, Component.literal("Payment"));
      MailMessage mail = new MailMessage(ALICE, "Bob", BOB, "Here you go", encode(parcel));
      assertFalse(mail.parcel().isEmpty());

      assertTrue(ItemStack.matches(parcel, mail.popParcel(registries)));
      assertTrue(mail.parcel().isEmpty());
      // Reading the mail again must not hand out a second copy
      assertTrue(mail.popParcel(registries).isEmpty());
   }

   @Test
   void letterHasNoParcelToHandOut(){
      MailMessage mail = new MailMessage(ALICE, "Bob", BOB, "Hello", new CompoundTag());
      assertTrue(mail.parcel().isEmpty());
      assertTrue(mail.popParcel(registries).isEmpty());
   }

   @Test
   void timeSinceSendingListsEveryNonZeroUnit(){
      long day = 86_400_000L;
      long hour = 3_600_000L;
      long minute = 60_000L;
      assertEquals("1 {text.fabricmail.days} 2 {text.fabricmail.hours} 3 {text.fabricmail.minutes} 4 {text.fabricmail.seconds}",
            timeDiff(day + 2 * hour + 3 * minute + 4_999L));
      assertEquals("2 {text.fabricmail.hours} 4 {text.fabricmail.seconds}", timeDiff(2 * hour + 4_000L));
      assertEquals("3 {text.fabricmail.days}", timeDiff(3 * day));
      // Less than a second shows zero seconds rather than an empty time
      assertEquals("0 {text.fabricmail.seconds}", timeDiff(999L));
      assertEquals("0 {text.fabricmail.seconds}", timeDiff(0L));
      // So does a timestamp ahead of the clock
      assertEquals("0 {text.fabricmail.seconds}", timeDiff(-90_000L));
   }
}
