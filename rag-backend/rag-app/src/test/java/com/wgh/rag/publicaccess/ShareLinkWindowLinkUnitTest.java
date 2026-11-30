package com.wgh.rag.publicaccess;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.wgh.rag.common.share.ChatShareTargetPort;
import com.wgh.rag.common.share.KnowledgeBaseShareTargetPort;
import com.wgh.rag.publicaccess.config.PublicAccessProperties;
import com.wgh.rag.publicaccess.entity.ShareLink;
import com.wgh.rag.publicaccess.mapper.ShareLinkMapper;
import com.wgh.rag.publicaccess.service.ShareLinkService;
import com.wgh.rag.publicaccess.service.SharePasswordGuard;
import com.wgh.rag.config.redis.RedisCommandPort;
import com.wgh.rag.data.tenant.DatabaseRoleTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 聊天窗口分享链接：复用、重建与级联吊销。
 */
class ShareLinkWindowLinkUnitTest {

    private final ShareLinkMapper shareLinkMapper = mock(ShareLinkMapper.class);
    private final ChatShareTargetPort chatTargets = mock(ChatShareTargetPort.class);
    private final KnowledgeBaseShareTargetPort knowledgeBaseTargets = mock(KnowledgeBaseShareTargetPort.class);
    private final PublicAccessProperties properties = new PublicAccessProperties();
    private final SharePasswordGuard passwordGuard = new SharePasswordGuard(
            new com.wgh.rag.publicaccess.service.DefaultPublicAccessStore(RedisCommandPort.disabled()),
            properties);
    private final DatabaseRoleTemplate roles = mock(DatabaseRoleTemplate.class);
    private final ShareLinkService service = new ShareLinkService(
            shareLinkMapper, chatTargets, knowledgeBaseTargets, properties, passwordGuard, roles);

    private ShareLink link(Long id, String token, boolean revoked, OffsetDateTime expiresAt) {
        ShareLink link = new ShareLink();
        link.setId(id);
        link.setToken(token);
        link.setScope(ShareLinkService.SCOPE_WINDOW);
        link.setTargetId(44L);
        link.setCreatedBy("admin");
        link.setRevoked(revoked);
        link.setExpiresAt(expiresAt);
        link.setMaxUses(0);
        link.setUseCount(0);
        return link;
    }

    @Test
    @DisplayName("同一窗口重复复制复用未吊销且未过期的记录")
    @SuppressWarnings("unchecked")
    void reuseActiveWindowLink() {
        ShareLink active = link(7L, "s_active", false, OffsetDateTime.now(ZoneOffset.UTC).plusDays(1));
        when(shareLinkMapper.selectList(any(Wrapper.class))).thenReturn(List.of(active));

        ShareLink result = service.createOrReuseWindowLink(44L, "窗口 A", "admin");

        assertSame(active, result);
        verify(shareLinkMapper, never()).insert(any(ShareLink.class));
    }

    @Test
    @DisplayName("候选均过期或已吊销时新建 WINDOW 链接")
    @SuppressWarnings("unchecked")
    void createNewWhenCandidatesInvalid() {
        ShareLink revoked = link(7L, "s_revoked", true, null);
        ShareLink expired = link(8L, "s_expired", false, OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        when(shareLinkMapper.selectList(any(Wrapper.class))).thenReturn(List.of(revoked, expired));
        when(chatTargets.windowExists(44L)).thenReturn(true);

        ShareLink result = service.createOrReuseWindowLink(44L, "窗口 A", "admin");

        assertNotSame(revoked, result);
        assertEquals(ShareLinkService.SCOPE_WINDOW, result.getScope());
        assertEquals(44L, result.getTargetId());
        assertTrue(result.getToken().startsWith("s_"));
        verify(shareLinkMapper).insert(result);
    }

    @Test
    @DisplayName("关闭分享/删除窗口时仅吊销未吊销的窗口链接")
    @SuppressWarnings("unchecked")
    void revokeWindowLinksOnlyActive() {
        ShareLink active = link(9L, "s_to_revoke", false, null);
        ShareLink alreadyRevoked = link(10L, "s_already", true, null);
        when(shareLinkMapper.selectList(any(Wrapper.class))).thenReturn(List.of(active, alreadyRevoked));

        int count = service.revokeWindowLinks(44L);

        assertEquals(1, count);
        assertTrue(active.getRevoked());
        verify(shareLinkMapper, times(1)).updateById(active);
        verify(shareLinkMapper, never()).updateById(alreadyRevoked);
    }
}
