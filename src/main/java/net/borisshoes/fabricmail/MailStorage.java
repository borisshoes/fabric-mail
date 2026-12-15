package net.borisshoes.fabricmail;

import com.mojang.authlib.GameProfile;
import net.borisshoes.borislib.BorisLib;
import net.borisshoes.borislib.callbacks.PendingItemReturns;
import net.borisshoes.borislib.datastorage.DataAccess;
import net.borisshoes.borislib.datastorage.DataKey;
import net.borisshoes.borislib.datastorage.DataRegistry;
import net.borisshoes.borislib.datastorage.DefaultPlayerData;
import net.borisshoes.borislib.datastorage.StorableData;
import net.borisshoes.borislib.utils.AlgoUtils;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.ValueInput;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;

import static net.borisshoes.fabricmail.FabricMail.MOD_ID;

public class MailStorage implements StorableData {
   
   public static final DataKey<MailStorage> KEY = DataRegistry.register(DataKey.ofGlobal(Identifier.fromNamespaceAndPath(MOD_ID, "mail"), MailStorage::new));
   
   public final List<MailMessage> mails = new ArrayList<>();
   private final List<CompoundTag> unreadableMails = new ArrayList<>();
   
   public MailStorage(){
   }
   
   public List<MailMessage> getMessages(){
      return mails;
   }
   
   public List<MailMessage> getMails(){
      return mails;
   }
   
   public boolean addMail(MailMessage mail){
      if(mails.stream().anyMatch(m -> mail.uuid().equals(m.uuid()))) return false;
      return mails.add(mail);
   }
   
   public boolean removeMail(UUID mailId){
      return mails.removeIf(m -> mailId.equals(m.uuid()));
   }
   
   public boolean removeMail(String mailId){
      return removeMail(AlgoUtils.getUUID(mailId));
   }
   
   public MailMessage getMail(UUID mailId){
      Optional<MailMessage> opt = mails.stream().filter(m -> mailId.equals(m.uuid())).findFirst();
      return opt.orElse(null);
   }
   
   public MailMessage getMail(String mailId){
      return getMail(AlgoUtils.getUUID(mailId));
   }
   
   public List<MailMessage> getMailsFor(ServerPlayer player){
      pruneInvalidMail();
      return mails.stream().filter(mail -> mail.recipientId().equals(player.getUUID())).toList();
   }
   
   public List<MailMessage> getMailsFrom(ServerPlayer player){
      pruneInvalidMail();
      return mails.stream().filter(mail -> mail.senderId().equals(player.getUUID())).toList();
   }
   
   public List<MailMessage> getMailsForOrFrom(ServerPlayer player){
      pruneInvalidMail();
      return mails.stream().filter(mail -> mail.recipientId().equals(player.getUUID()) || mail.senderId().equals(player.getUUID())).toList();
   }
   
   public void clearMailFor(ServerPlayer player){
      pruneInvalidMail();
      mails.removeIf(mail -> mail.recipientId().equals(player.getUUID()));
   }
   
   static void giveItems(UUID playerId, ItemStack stack){
      PendingItemReturns.queue(playerId, stack, -1);
   }
   
   private void pruneInvalidMail(){
      if(mails.stream().allMatch(MailMessage::checkValidNoResolve)) return;
      pruneInvalidMail(DataAccess.snapshotAllPlayerData(BorisLib.PLAYER_DATA_KEY).values(), BorisLib.SERVER.registryAccess(), MailStorage::giveItems);
   }
   
   // Mail stored before 2.2.1 can lack its recipient's id. It is looked up from the stored name; mail whose recipient
   // cannot be found is removed, and an unclaimed parcel in it goes back to the sender
   void pruneInvalidMail(Collection<DefaultPlayerData> players, HolderLookup.Provider registries, BiConsumer<UUID, ItemStack> giveItems){
      Iterator<MailMessage> iterator = mails.iterator();
      while(iterator.hasNext()){
         MailMessage mail = iterator.next();
         if(mail.checkValidNoResolve()) continue;
         if(mail.recipientId() == null && mail.recipient() != null && !mail.recipient().isEmpty()){
            NameAndId recipient = FabricMail.resolveStoredRecipient(players, mail.recipient());
            if(recipient != null){
               mail.resolveRecipientId(recipient.id());
               FabricMail.LOGGER.info("Resolved the recipient of mail {} to {} ({})", mail.uuid(), recipient.name(), recipient.id());
               if(mail.checkValidNoResolve()) continue;
            }
         }
         
         iterator.remove();
         CompoundTag parcelTag = mail.parcel();
         ItemStack parcel = mail.popParcel(registries);
         boolean hasSender = mail.senderId() != null && !mail.senderId().equals(AlgoUtils.getUUID(BorisLib.BLANK_UUID));
         if(parcel.isEmpty()){
            FabricMail.LOGGER.warn("Removed mail {} from {} to {}: its recipient could not be found", mail.uuid(), mail.sender(), mail.recipient());
         }else if(hasSender){
            giveItems.accept(mail.senderId(), parcel);
            FabricMail.LOGGER.warn("Removed mail {} from {} to {}: its recipient could not be found. Its parcel was returned to the sender", mail.uuid(), mail.sender(), mail.recipient());
         }else{
            FabricMail.LOGGER.warn("Removed mail {} from {} to {}: its recipient could not be found, and its parcel has no sender to go back to: {}", mail.uuid(), mail.sender(), mail.recipient(), parcelTag);
         }
      }
   }
   
   @Override
   public void read(ValueInput view){
      mails.clear();
      unreadableMails.clear();
      for(CompoundTag mailTag : view.listOrEmpty("mail", CompoundTag.CODEC)){
         try{
            mails.add(new MailMessage(
                  new NameAndId(AlgoUtils.getUUID(mailTag.getStringOr("sender_id", "")), mailTag.getStringOr("sender", "")),
                  mailTag.getStringOr("recipient", ""),
                  FabricMail.getIdOrNull(mailTag.getStringOr("recipient_id", "")),
                  mailTag.getStringOr("message", ""),
                  UUID.fromString(mailTag.getStringOr("uuid", "")),
                  mailTag.getLongOr("timestamp", 0L),
                  mailTag.getCompound("parcel").orElse(new CompoundTag())));
         }catch(Exception e){
            FabricMail.LOGGER.warn("Could not read stored mail, it is kept unchanged: {} ({})", mailTag, e.toString());
            unreadableMails.add(mailTag.copy());
         }
      }
   }
   
   @Override
   public void writeNbt(CompoundTag tag){
      try{
         ListTag mailList = new ListTag();
         for(MailMessage mail : mails){
            CompoundTag mailTag = new CompoundTag();
            mailTag.putString("sender", mail.sender());
            mailTag.putString("sender_id", mail.senderId() == null ? "" : mail.senderId().toString());
            mailTag.putString("recipient", mail.recipient());
            mailTag.putString("recipient_id", mail.recipientId() == null ? "" : mail.recipientId().toString());
            mailTag.putString("message", mail.message());
            mailTag.putString("uuid", mail.uuid().toString());
            mailTag.putLong("timestamp", mail.timestamp());
            mailTag.put("parcel", mail.parcel());
            mailList.add(mailTag);
         }
         for(CompoundTag unreadable : unreadableMails){
            mailList.add(unreadable.copy());
         }
         tag.put("mail", mailList);
      }catch(Exception e){
         e.printStackTrace();
      }
   }
}
