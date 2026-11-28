package com.oci.ocimanager.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import org.telegram.telegrambots.meta.api.objects.message.Message;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.mockito.Mockito.*;

class TelegramPrivateChatTest {
    private static final long ADMIN = 123L;
    private static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFdxcXFxcXFxcXFxcXFxcXFxcXFxcXFxcXFxcXFxcXFx test";
    private final TelegramBotService bot = spy(new TelegramBotService());
    private final OciCloudService cloud = mock(OciCloudService.class);
    private final LocalCacheService cache = spy(new LocalCacheService());

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(bot, "adminId", String.valueOf(ADMIN));
        ReflectionTestUtils.setField(bot, "reinstallPublicKey", KEY);
        ReflectionTestUtils.setField(bot, "ociCloudService", cloud);
        ReflectionTestUtils.setField(bot, "redisTemplate", cache);
        doNothing().when(bot).answerCallback(anyString(), anyString(), anyBoolean());
        doNothing().when(bot).sendHtmlText(anyLong(), anyString());
        doNothing().when(bot).updateMessage(anyLong(), anyInt(), anyString(), any());
    }

    @AfterEach
    void close() {
        bot.destroy();
        cache.shutdown();
    }

    @ParameterizedTest
    @ValueSource(strings = {"group", "supergroup", "channel", "unknown"})
    void ignoresCommandsAndOldButtonsOutsidePrivateChat(String type) {
        assertIgnored(type, ADMIN, ADMIN);
    }

    @Test
    void ignoresWrongSenderOrPrivateChatRecipient() {
        assertIgnored("private", 456L, 456L);
        assertIgnored("private", 456L, ADMIN);
        assertIgnored("private", ADMIN, 456L);
    }

    private void assertIgnored(String type, long chatId, long userId) {
        bot.handleUpdate(update(type, chatId, userId, null));
        bot.handleUpdate(update(type, chatId, userId, "do_reinst_session_0"));
        verify(bot, never()).sendHtmlText(anyLong(), anyString());
        verify(bot, never()).answerCallback(anyString(), anyString(), anyBoolean());
        verifyNoInteractions(cache, cloud);
    }

    @Test
    void allowsAdminHelpInPrivateChat() {
        bot.handleUpdate(update("private", ADMIN, ADMIN, null));
        verify(bot).sendHtmlText(eq(ADMIN), contains("/help"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not an OpenSSH public key"})
    void refusesReinstallWithoutConfiguredPublicKey(String invalidKey) {
        ReflectionTestUtils.setField(bot, "reinstallPublicKey", invalidKey);
        bot.handleUpdate(update("private", ADMIN, ADMIN, "do_reinst_session_0"));
        verify(bot).answerCallback(eq("query"), contains("网页面板"), eq(true));
        verifyNoInteractions(cache, cloud);
    }

    @Test
    void privateReinstallUsesConfiguredKeyAndNoPassword() throws Exception {
        cache.opsForValue().set("oci:tg_reinst_ocid:session", "inst", 1, TimeUnit.MINUTES);
        cache.opsForValue().set("oci:tg_reinst_val:session:0", "Ubuntu|24.04", 1, TimeUnit.MINUTES);
        cache.opsForValue().set("oci:tg_reinst_name:session:0", "Ubuntu", 1, TimeUnit.MINUTES);
        when(cloud.syncAllInstances()).thenReturn(Map.of("inst", Map.of("account", "acc", "name", "vm")));
        when(cloud.getBootVolumes("acc")).thenReturn(List.of());
        when(cloud.reinstallInstance("inst", "acc", null, "Ubuntu", "24.04", null, KEY, null)).thenReturn(true);

        bot.handleUpdate(update("private", ADMIN, ADMIN, "do_reinst_session_0"));

        verify(cloud, timeout(3000)).startReinstallMonitor("inst", "acc", "vm", null, false);
        verify(cloud).reinstallInstance("inst", "acc", null, "Ubuntu", "24.04", null, KEY, null);
        verify(bot).sendHtmlText(eq(ADMIN), argThat(s -> s.contains("SSH 公钥") && !s.contains("密码") && !s.contains(KEY)));
    }

    private Update update(String type, long chatId, long userId, String data) {
        Chat chat = mock(Chat.class);
        when(chat.getType()).thenReturn(type);
        when(chat.getId()).thenReturn(chatId);
        User sender = mock(User.class);
        when(sender.getId()).thenReturn(userId);
        Message message = mock(Message.class);
        when(message.getChat()).thenReturn(chat);
        when(message.getChatId()).thenReturn(chatId);
        when(message.getMessageId()).thenReturn(1);
        Update update = new Update();
        if (data == null) {
            when(message.getFrom()).thenReturn(sender);
            when(message.hasText()).thenReturn(true);
            when(message.getText()).thenReturn("/help");
            update.setMessage(message);
        } else {
            CallbackQuery callback = new CallbackQuery();
            callback.setId("query");
            callback.setMessage(message);
            callback.setFrom(sender);
            callback.setData(data);
            update.setCallbackQuery(callback);
        }
        return update;
    }
}
