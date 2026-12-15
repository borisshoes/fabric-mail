package net.borisshoes.fabricmail;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import net.borisshoes.borislib.config.ConfigManager;
import net.borisshoes.borislib.datastorage.DefaultPlayerData;
import net.fabricmc.fabric.api.permission.v1.PermissionContext;
import net.fabricmc.fabric.api.permission.v1.PermissionEvents;
import net.fabricmc.fabric.api.permission.v1.PermissionNode;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.ParseBox;
import net.minecraft.commands.SuggestionBox;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class FabricMailTest {
   private static final UUID ALICE = UUID.fromString("3f2a9c1e-5b7d-4e8f-a0b1-c2d3e4f5a6b7");
   private static final UUID BOB = UUID.fromString("8e7d6c5b-4a39-4281-9f0e-1d2c3b4a5968");
   private static final String MAIL_ID = "0d1e2f3a-4b5c-4d6e-8f70-8192a3b4c5d6";
   // Stands in for a permissions mod such as LuckPerms: the nodes of command sources with this name are answered from
   // PERMISSIONS, and nodes it has no value for fall back to the source's permission level
   private static final String SOURCE_NAME = "FabricMailTest";
   private static final Map<Identifier, Boolean> PERMISSIONS = new HashMap<>();
   private static HolderLookup.Provider registries;

   @TempDir
   static Path configDir;

   @BeforeAll
   static void bootstrap(){
      // Parcels are real item stacks, which need their default components bound
      TestBootstrap.init();
      registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
      // Registering the commands builds the config command, so the config must exist; an absolute file name keeps it in the temp dir
      FabricMail.CONFIG = new ConfigManager(FabricMail.MOD_ID, "Fabric Mail", configDir.resolve("FabricMail.properties").toAbsolutePath().toString(), FabricMail.CONFIG_SETTINGS);
      // Fabric events cannot be unregistered, so the listener only answers this test's own command sources
      PermissionEvents.ON_REQUEST.register(new PermissionEvents.OnRequest(){
         @Override
         public <T> T handlePermissionRequest(PermissionContext context, PermissionNode<T> permission){
            if(!SOURCE_NAME.equals(context.get(PermissionContext.NAME))) return null;
            return permission.cast(PERMISSIONS.get(permission.key()));
         }
      });
   }

   @AfterAll
   static void clearConfig(){
      FabricMail.CONFIG = null;
   }

   @BeforeEach
   void setUp(){
      PERMISSIONS.clear();
   }

   private static Identifier node(String path){
      return Identifier.fromNamespaceAndPath(FabricMail.MOD_ID, path);
   }

   /** @return a console-like command source with the given permission level that records the messages it is sent */
   private static CommandSourceStack source(PermissionLevel level, List<Component> messages){
      CommandSource output = new CommandSource(){
         @Override
         public void sendSystemMessage(Component message){
            messages.add(message);
         }

         @Override
         public boolean acceptsSuccess(){
            return true;
         }

         @Override
         public boolean acceptsFailure(){
            return true;
         }

         @Override
         public boolean shouldInformAdmins(){
            return false;
         }
      };
      return new CommandSourceStack(output, Vec3.ZERO, Vec2.ZERO, null, LevelBasedPermissionSet.forLevel(level), Component.literal(SOURCE_NAME), null);
   }

   private static CommandSourceStack source(PermissionLevel level){
      return source(level, new ArrayList<>());
   }

   /** @return the translation key of a message; failures arrive wrapped in an empty component */
   private static String translationKey(Component message){
      if(message.getContents() instanceof TranslatableContents translatable) return translatable.getKey();
      for(Component sibling : message.getSiblings()){
         String key = translationKey(sibling);
         if(key != null) return key;
      }
      return null;
   }

   private static CommandDispatcher<CommandSourceStack> registeredCommands(){
      CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
      FabricMail.registerCommands(dispatcher, CommandBuildContext.simple(FeatureFlags.DEFAULT_FLAGS), Commands.CommandSelection.DEDICATED);
      return dispatcher;
   }

   private static Set<String> childNames(CommandNode<CommandSourceStack> node){
      return node.getChildren().stream().map(CommandNode::getName).collect(Collectors.toSet());
   }

   private static MailMessage parcelMail(){
      CompoundTag parcel = (CompoundTag) ItemStack.CODEC.encodeStart(RegistryOps.create(NbtOps.INSTANCE, registries), new ItemStack(Items.DIAMOND, 4)).getOrThrow();
      return new MailMessage(new NameAndId(ALICE, "Alice"), "Bob", BOB, "Diamonds", parcel);
   }

   private static MailMessage letter(){
      return new MailMessage(new NameAndId(ALICE, "Alice"), "Bob", BOB, "Hello", new CompoundTag());
   }

   private static DefaultPlayerData storedPlayer(UUID id, String username){
      CompoundTag tag = new CompoundTag();
      tag.putString("username", username);
      DefaultPlayerData data = new DefaultPlayerData(id);
      data.read(TagValueInput.create(ProblemReporter.DISCARDING, registries, tag));
      return data;
   }

   @Test
   void commandTreeConvertsLikeAServerStart(){
      CommandDispatcher<CommandSourceStack> dispatcher = registeredCommands();
      // The Commands constructor runs both conversions when the server starts; they throw on a Brigadier argument type,
      // a plain requires lambda or an unwrapped suggestion provider
      assertDoesNotThrow(() -> SuggestionBox.fromFullTree(dispatcher));
      assertDoesNotThrow(() -> ParseBox.fromFullTree(dispatcher));

      CommandNode<CommandSourceStack> mail = dispatcher.getRoot().getChild("mail");
      assertEquals(Set.of("gui", "list", "outbound", "revoke", "read", "delete", "send", "parcel", "broadcast", "airdrop"), childNames(mail));
      for(String command : List.of("send", "parcel")){
         ArgumentCommandNode<?, ?> recipient = assertInstanceOf(ArgumentCommandNode.class, mail.getChild(command).getChild("player"));
         assertNotNull(recipient.getCustomSuggestions(), command);
      }
      assertNotNull(dispatcher.getRoot().getChild("mailconfig"));
   }

   @Test
   void playersCanMailAndOnlyGamemastersCanBroadcastByDefault(){
      CommandNode<CommandSourceStack> mail = registeredCommands().getRoot().getChild("mail");
      for(String command : List.of("gui", "list", "outbound", "revoke", "read", "delete", "send", "parcel")){
         assertTrue(mail.getChild(command).canUse(source(PermissionLevel.ALL)), command);
      }
      for(String command : List.of("broadcast", "airdrop")){
         assertFalse(mail.getChild(command).canUse(source(PermissionLevel.MODERATORS)), command);
         assertTrue(mail.getChild(command).canUse(source(PermissionLevel.GAMEMASTERS)), command);
      }
   }

   @Test
   void commandsCheckTheirOwnPermissionNodes(){
      // Existing grants use the nodes fabricmail.mail.<command>, so the names must not change
      CommandNode<CommandSourceStack> mail = registeredCommands().getRoot().getChild("mail");
      for(String command : List.of("gui", "list", "outbound", "send", "parcel", "broadcast", "airdrop")){
         PERMISSIONS.clear();
         PERMISSIONS.put(node("mail." + command), false);
         assertFalse(mail.getChild(command).canUse(source(PermissionLevel.OWNERS)), command);
         PERMISSIONS.put(node("mail." + command), true);
         assertTrue(mail.getChild(command).canUse(source(PermissionLevel.ALL)), command);
      }
   }

   @Test
   void readDeleteAndRevokeCheckTheirNodeBeforeAnythingElse() throws CommandSyntaxException{
      CommandDispatcher<CommandSourceStack> dispatcher = registeredCommands();
      for(String command : List.of("read", "delete", "revoke")){
         PERMISSIONS.clear();
         PERMISSIONS.put(node("mail." + command), false);
         List<Component> messages = new ArrayList<>();
         assertEquals(-1, dispatcher.execute("mail " + command + " " + MAIL_ID, source(PermissionLevel.OWNERS, messages)), command);
         assertEquals(List.of("text.fabricmail.no_permission"), messages.stream().map(FabricMailTest::translationKey).toList(), command);
      }
   }

   @Test
   void readDeleteAndRevokeAreOpenToEveryoneByDefault() throws CommandSyntaxException{
      // The console passes the permission check and is then turned away for not having a mailbox
      CommandDispatcher<CommandSourceStack> dispatcher = registeredCommands();
      Map<String, String> failures = Map.of(
            "read", "text.fabricmail.only_players_receive",
            "delete", "text.fabricmail.only_players_delete",
            "revoke", "text.fabricmail.only_players_receive");
      for(Map.Entry<String, String> failure : failures.entrySet()){
         List<Component> messages = new ArrayList<>();
         assertEquals(-1, dispatcher.execute("mail " + failure.getKey() + " " + MAIL_ID, source(PermissionLevel.ALL, messages)), failure.getKey());
         assertEquals(List.of(failure.getValue()), messages.stream().map(FabricMailTest::translationKey).toList(), failure.getKey());
      }
   }

   @Test
   void onlyUncollectedParcelsCountTowardsTheLimit(){
      MailMessage collected = parcelMail();
      collected.popParcel(registries);
      List<MailMessage> outbound = List.of(parcelMail(), letter(), parcelMail(), collected);
      CommandSourceStack player = source(PermissionLevel.ALL);
      assertNull(FabricMail.checkParcelLimit(player, outbound, 3));
      assertEquals(Component.translatable("text.fabricmail.max_outbound_reached"), FabricMail.checkParcelLimit(player, outbound, 2));
   }

   @Test
   void limitOfZeroDisablesParcels(){
      assertEquals(Component.translatable("text.fabricmail.parcel_disabled"), FabricMail.checkParcelLimit(source(PermissionLevel.ALL), List.of(), 0));
   }

   @Test
   void gamemastersBypassTheParcelLimit(){
      List<MailMessage> outbound = List.of(parcelMail(), parcelMail());
      CommandSourceStack gamemaster = source(PermissionLevel.GAMEMASTERS);
      assertNull(FabricMail.checkParcelLimit(gamemaster, outbound, 2));
      assertNull(FabricMail.checkParcelLimit(gamemaster, outbound, 0));
      assertEquals(Component.translatable("text.fabricmail.max_outbound_reached"), FabricMail.checkParcelLimit(source(PermissionLevel.MODERATORS), outbound, 2));
   }

   @Test
   void bypassNodeOverridesThePermissionLevel(){
      List<MailMessage> outbound = List.of(parcelMail(), parcelMail());
      PERMISSIONS.put(node("mail.parcel.bypass_limit"), true);
      assertNull(FabricMail.checkParcelLimit(source(PermissionLevel.ALL), outbound, 2));
      assertNull(FabricMail.checkParcelLimit(source(PermissionLevel.ALL), outbound, 0));
      PERMISSIONS.put(node("mail.parcel.bypass_limit"), false);
      assertEquals(Component.translatable("text.fabricmail.max_outbound_reached"), FabricMail.checkParcelLimit(source(PermissionLevel.OWNERS), outbound, 2));
   }

   @Test
   void storedRecipientIsFoundByNameInAnyCase(){
      List<DefaultPlayerData> players = List.of(storedPlayer(ALICE, "Alice"), storedPlayer(BOB, "Bob"));
      // The mail is addressed with the stored spelling of the name
      assertEquals(new NameAndId(BOB, "Bob"), FabricMail.resolveStoredRecipient(players, "bOB"));
      assertNull(FabricMail.resolveStoredRecipient(players, "Carol"));
   }

   @Test
   void sharedStoredNameResolvesToNobody(){
      // One player renamed and another took the name; nobody can tell who holds it now, so neither gets the mail
      List<DefaultPlayerData> players = List.of(storedPlayer(ALICE, "Steve"), storedPlayer(BOB, "steve"));
      assertNull(FabricMail.resolveStoredRecipient(players, "Steve"));
   }
}
