package net.borisshoes.fabricmail;

import net.borisshoes.borislib.datastorage.DefaultPlayerData;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.TagValueInput;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;

class MailStorageTest {
   private static final UUID ALICE = UUID.fromString("3f2a9c1e-5b7d-4e8f-a0b1-c2d3e4f5a6b7");
   private static final UUID BOB = UUID.fromString("8e7d6c5b-4a39-4281-9f0e-1d2c3b4a5968");
   private static final UUID CAROL = UUID.fromString("c4b3a291-8f7e-4d6c-b5a4-938271605f4e");
   private static final UUID MAIL_ID = UUID.fromString("0d1e2f3a-4b5c-4d6e-8f70-8192a3b4c5d6");
   private static final UUID OTHER_MAIL_ID = UUID.fromString("5a6b7c8d-9e0f-4a1b-8c2d-3e4f5a6b7c8d");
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

   private static String name(UUID player){
      return player.equals(ALICE) ? "Alice" : player.equals(BOB) ? "Bob" : "Carol";
   }

   private static MailMessage letter(UUID from, UUID to){
      return new MailMessage(new NameAndId(from, name(from)), name(to), to, "Hello", new CompoundTag());
   }

   private static CompoundTag write(MailStorage storage){
      CompoundTag tag = new CompoundTag();
      storage.writeNbt(tag);
      return tag;
   }

   private static MailStorage read(CompoundTag tag){
      MailStorage storage = new MailStorage();
      storage.read(TagValueInput.create(ProblemReporter.DISCARDING, registries, tag));
      return storage;
   }

   /** @return a mail as existing worlds store it */
   private static CompoundTag storedMail(String senderId, String recipientId, String mailId, CompoundTag parcel){
      CompoundTag mail = new CompoundTag();
      mail.putString("sender", "Alice");
      mail.putString("sender_id", senderId);
      mail.putString("recipient", "Bob");
      mail.putString("recipient_id", recipientId);
      mail.putString("message", "Hi");
      mail.putString("uuid", mailId);
      mail.putLong("timestamp", 1234L);
      mail.put("parcel", parcel);
      return mail;
   }

   private static CompoundTag mailbox(CompoundTag... mails){
      ListTag list = new ListTag();
      for(CompoundTag mail : mails){
         list.add(mail);
      }
      CompoundTag stored = new CompoundTag();
      stored.put("mail", list);
      return stored;
   }

   private static DefaultPlayerData storedPlayer(UUID id, String username){
      CompoundTag tag = new CompoundTag();
      tag.putString("username", username);
      DefaultPlayerData data = new DefaultPlayerData(id);
      data.read(TagValueInput.create(ProblemReporter.DISCARDING, registries, tag));
      return data;
   }

   /** Records the items handed out, where the server queues them for the player */
   private static BiConsumer<UUID, ItemStack> recordInto(List<Map.Entry<UUID, ItemStack>> given){
      return (player, stack) -> given.add(Map.entry(player, stack));
   }

   /**
    * MailStorage only asks a player for its UUID, so a player allocated without running its constructor (which needs a
    * live server and level) is enough once the UUID is set. The same approach as BorisLib's test server.
    */
   private static ServerPlayer player(UUID id){
      try{
         // Looked up reflectively so javac does not warn about the internal API
         Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
         Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
         unsafeField.setAccessible(true);
         Object unsafe = unsafeField.get(null);
         Method allocate = unsafeClass.getMethod("allocateInstance", Class.class);
         ServerPlayer player = (ServerPlayer) allocate.invoke(unsafe, ServerPlayer.class);
         player.setUUID(id);
         return player;
      }catch(ReflectiveOperationException e){
         throw new IllegalStateException("Could not create the test player", e);
      }
   }

   @Test
   void mailRoundTripsWithItsParcel(){
      ItemStack parcel = new ItemStack(Items.DIAMOND_SWORD);
      parcel.set(DataComponents.CUSTOM_NAME, Component.literal("Grandpa's Sword"));
      parcel.setDamageValue(42);
      MailStorage storage = new MailStorage();
      storage.addMail(new MailMessage(new NameAndId(ALICE, "Alice"), "Bob", BOB, "Take good care of it", MAIL_ID, 1_700_000_000_000L, encode(parcel)));
      storage.addMail(letter(BOB, ALICE));

      MailStorage loaded = read(write(storage));
      assertEquals(2, loaded.getMails().size());
      MailMessage mail = loaded.getMail(MAIL_ID);
      assertEquals("Alice", mail.sender());
      assertEquals(ALICE, mail.senderId());
      assertEquals("Bob", mail.recipient());
      assertEquals(BOB, mail.recipientId());
      assertEquals("Take good care of it", mail.message());
      assertEquals(1_700_000_000_000L, mail.timestamp());
      assertTrue(mail.checkValidNoResolve());
      // The parcel keeps every component of the sent item
      assertTrue(ItemStack.matches(parcel, mail.popParcel(registries)));
      assertTrue(loaded.getMails().get(1).parcel().isEmpty());
   }

   @Test
   void writesThePinnedLayout(){
      // Existing worlds store their mail under these keys
      ItemStack parcel = new ItemStack(Items.DIAMOND, 3);
      MailStorage storage = new MailStorage();
      storage.addMail(new MailMessage(new NameAndId(ALICE, "Alice"), "Bob", BOB, "Hi Bob", MAIL_ID, 1234L, encode(parcel)));
      ListTag list = write(storage).getListOrEmpty("mail");
      assertEquals(1, list.size());
      CompoundTag mail = list.getCompoundOrEmpty(0);
      assertEquals("Alice", mail.getStringOr("sender", ""));
      assertEquals(ALICE.toString(), mail.getStringOr("sender_id", ""));
      assertEquals("Bob", mail.getStringOr("recipient", ""));
      assertEquals(BOB.toString(), mail.getStringOr("recipient_id", ""));
      assertEquals("Hi Bob", mail.getStringOr("message", ""));
      assertEquals(MAIL_ID.toString(), mail.getStringOr("uuid", ""));
      assertEquals(1234L, mail.getLongOr("timestamp", 0L));
      assertEquals(encode(parcel), mail.getCompoundOrEmpty("parcel"));
   }

   @Test
   void claimedParcelStaysClaimedAfterARestart(){
      MailStorage storage = new MailStorage();
      storage.addMail(new MailMessage(new NameAndId(ALICE, "Alice"), "Bob", BOB, "Hi", MAIL_ID, 1234L, encode(new ItemStack(Items.EMERALD, 5))));
      assertFalse(storage.getMail(MAIL_ID).popParcel(registries).isEmpty());

      MailMessage reloaded = read(write(storage)).getMail(MAIL_ID);
      // Reading keeps the mail in the mailbox, but its parcel is gone
      assertNotNull(reloaded);
      assertTrue(reloaded.parcel().isEmpty());
      assertTrue(reloaded.popParcel(registries).isEmpty());
   }

   @Test
   void malformedMailIsKeptAsStoredWithoutLosingTheRest(){
      CompoundTag first = storedMail(ALICE.toString(), BOB.toString(), MAIL_ID.toString(), new CompoundTag());
      // An empty mail id cannot be read
      CompoundTag broken = storedMail(ALICE.toString(), BOB.toString(), "", encode(new ItemStack(Items.DIAMOND, 2)));
      CompoundTag last = storedMail(BOB.toString(), ALICE.toString(), OTHER_MAIL_ID.toString(), new CompoundTag());

      MailStorage storage = read(mailbox(first, broken.copy(), last));
      // The mail after the broken one is still read
      assertEquals(2, storage.getMails().size());
      assertNotNull(storage.getMail(MAIL_ID));
      assertNotNull(storage.getMail(OTHER_MAIL_ID));

      // Saving writes the broken mail back unchanged, so nothing is lost
      ListTag saved = write(storage).getListOrEmpty("mail");
      assertEquals(3, saved.size());
      assertTrue(saved.contains(broken));
      // and it stays that way across further loads and saves
      assertEquals(saved, write(read(write(storage))).getListOrEmpty("mail"));
   }

   @Test
   void mailWithoutARecipientIdIsResolvedFromTheStoredName(){
      // Before 2.2.1 mail was stored before its recipient's id was looked up, so a save in between left recipient_id empty
      ItemStack parcel = new ItemStack(Items.EMERALD, 3);
      MailStorage storage = read(mailbox(storedMail(ALICE.toString(), "", MAIL_ID.toString(), encode(parcel))));
      assertNull(storage.getMail(MAIL_ID).recipientId());
      assertFalse(storage.getMail(MAIL_ID).checkValidNoResolve());

      List<Map.Entry<UUID, ItemStack>> given = new ArrayList<>();
      storage.pruneInvalidMail(List.of(storedPlayer(ALICE, "Alice"), storedPlayer(BOB, "Bob")), registries, recordInto(given));
      MailMessage mail = storage.getMail(MAIL_ID);
      assertEquals(BOB, mail.recipientId());
      assertTrue(mail.checkValidNoResolve());
      // The mail reaches Bob as normal, parcel and all
      assertEquals(List.of(), given);
      assertEquals(List.of(mail), storage.getMailsFor(player(BOB)));
      assertTrue(ItemStack.matches(parcel, mail.popParcel(registries)));
      assertEquals(BOB.toString(), write(storage).getListOrEmpty("mail").getCompoundOrEmpty(0).getStringOr("recipient_id", ""));
   }

   @Test
   void unresolvableMailIsRemovedAndItsParcelGoesBackToTheSender(){
      ItemStack parcel = new ItemStack(Items.EMERALD, 3);
      MailStorage storage = read(mailbox(
            storedMail(ALICE.toString(), "", MAIL_ID.toString(), encode(parcel)),
            storedMail(ALICE.toString(), "", OTHER_MAIL_ID.toString(), new CompoundTag())));

      List<Map.Entry<UUID, ItemStack>> given = new ArrayList<>();
      // Nobody is stored as Bob
      storage.pruneInvalidMail(List.of(storedPlayer(ALICE, "Alice")), registries, recordInto(given));
      assertEquals(List.of(), storage.getMails());
      assertEquals(1, given.size());
      assertEquals(ALICE, given.getFirst().getKey());
      assertTrue(ItemStack.matches(parcel, given.getFirst().getValue()));
   }

   @Test
   void unresolvableMailWithoutASenderIsRemovedWithoutReturningItsParcel(){
      MailStorage storage = read(mailbox(storedMail("", "", MAIL_ID.toString(), encode(new ItemStack(Items.EMERALD, 3)))));

      List<Map.Entry<UUID, ItemStack>> given = new ArrayList<>();
      storage.pruneInvalidMail(List.of(storedPlayer(ALICE, "Alice")), registries, recordInto(given));
      // There is nobody to return it to, so it is only logged
      assertEquals(List.of(), storage.getMails());
      assertEquals(List.of(), given);
   }

   @Test
   void sendingTheSameMailTwiceKeepsOneCopy(){
      MailStorage storage = new MailStorage();
      MailMessage mail = letter(ALICE, BOB);
      assertTrue(storage.addMail(mail));
      assertFalse(storage.addMail(mail));
      assertEquals(List.of(mail), storage.getMails());
   }

   @Test
   void inboxAndOutboxOnlyShowThePlayersOwnMail(){
      MailStorage storage = new MailStorage();
      MailMessage aliceToBob = letter(ALICE, BOB);
      MailMessage bobToAlice = letter(BOB, ALICE);
      MailMessage carolToAlice = letter(CAROL, ALICE);
      MailMessage bobToCarol = letter(BOB, CAROL);
      storage.addMail(aliceToBob);
      storage.addMail(bobToAlice);
      storage.addMail(carolToAlice);
      storage.addMail(bobToCarol);

      ServerPlayer alice = player(ALICE);
      assertEquals(List.of(bobToAlice, carolToAlice), storage.getMailsFor(alice));
      assertEquals(List.of(aliceToBob), storage.getMailsFrom(alice));
      assertEquals(List.of(aliceToBob, bobToAlice, carolToAlice), storage.getMailsForOrFrom(alice));
      assertEquals(List.of(), storage.getMailsFor(player(UUID.fromString("00000000-0000-4000-8000-000000000001"))));
   }

   @Test
   void deletingAllMailOnlyDeletesTheReceivedMail(){
      MailStorage storage = new MailStorage();
      MailMessage aliceToBob = letter(ALICE, BOB);
      MailMessage bobToAlice = letter(BOB, ALICE);
      MailMessage carolToAlice = letter(CAROL, ALICE);
      MailMessage carolToBob = letter(CAROL, BOB);
      storage.addMail(aliceToBob);
      storage.addMail(bobToAlice);
      storage.addMail(carolToAlice);
      storage.addMail(carolToBob);

      storage.clearMailFor(player(ALICE));
      // Mail Alice sent is still waiting for its recipient, and nobody else's mail is touched
      assertEquals(List.of(aliceToBob, carolToBob), storage.getMails());
   }

   @Test
   void deletingMailDestroysItsUnclaimedParcel(){
      // Intended: deleting is how players get rid of unwanted parcels, so the parcel goes with the mail and nobody gets it
      MailStorage storage = new MailStorage();
      MailMessage byId = new MailMessage(new NameAndId(BOB, "Bob"), "Alice", ALICE, "Gold", MAIL_ID, 1234L, encode(new ItemStack(Items.GOLD_INGOT, 7)));
      MailMessage byClear = new MailMessage(new NameAndId(CAROL, "Carol"), "Alice", ALICE, "Gems", OTHER_MAIL_ID, 1234L, encode(new ItemStack(Items.DIAMOND, 2)));
      storage.addMail(byId);
      storage.addMail(byClear);

      assertTrue(storage.removeMail(MAIL_ID.toString()));
      storage.clearMailFor(player(ALICE));
      assertEquals(List.of(), storage.getMails());
      assertEquals(0, write(storage).getListOrEmpty("mail").size());
      // Neither parcel was taken out of its mail to be handed to anyone
      assertFalse(byId.parcel().isEmpty());
      assertFalse(byClear.parcel().isEmpty());
   }

   @Test
   void mailIsFoundAndDeletedById(){
      MailStorage storage = new MailStorage();
      MailMessage kept = letter(ALICE, BOB);
      MailMessage deleted = new MailMessage(new NameAndId(BOB, "Bob"), "Alice", ALICE, "Bye", MAIL_ID, 1234L, new CompoundTag());
      storage.addMail(kept);
      storage.addMail(deleted);
      assertSame(deleted, storage.getMail(MAIL_ID.toString()));

      assertTrue(storage.removeMail(MAIL_ID.toString()));
      assertNull(storage.getMail(MAIL_ID));
      assertFalse(storage.removeMail(MAIL_ID));
      // Ids typed into commands may be anything
      assertNull(storage.getMail("not-a-mail-id"));
      assertFalse(storage.removeMail("not-a-mail-id"));
      assertEquals(List.of(kept), storage.getMails());
   }

   @Test
   void revokingReturnsTheParcelAndTakesTheMailBack(){
      ItemStack parcel = new ItemStack(Items.GOLD_INGOT, 7);
      MailStorage storage = new MailStorage();
      storage.addMail(new MailMessage(new NameAndId(ALICE, "Alice"), "Bob", BOB, "Oops", MAIL_ID, 1234L, encode(parcel)));

      // As /mail revoke does: find the mail in the sender's outbox, return its parcel and remove it
      MailMessage revoked = storage.getMailsFrom(player(ALICE)).getFirst();
      assertTrue(ItemStack.matches(parcel, revoked.popParcel(registries)));
      assertTrue(storage.removeMail(revoked.uuid().toString()));
      assertEquals(List.of(), storage.getMailsFor(player(BOB)));
      assertEquals(List.of(), storage.getMailsFrom(player(ALICE)));
   }
}
