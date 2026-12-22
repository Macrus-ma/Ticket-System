package com.ticket.user.repository.impl.account;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticket.user.converter.account.TicketUserConverterImpl;
import com.ticket.user.entity.account.TicketUser;
import com.ticket.user.entity.po.account.TicketUserPO;
import com.ticket.user.mapper.account.TicketUserMapper;
import com.ticket.user.security.account.AesGcmCipher;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TicketUserRepositoryImplTest {
    @Test
    void scopesSelectedIdsBeforeDecrypting() {
        var builder = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        builder.setCurrentNamespace(TicketUserMapper.class.getName());
        TableInfoHelper.initTableInfo(builder, TicketUserPO.class);
        TicketUserMapper mapper = mock();
        var cipher = AesGcmCipher.fromBase64(Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32)));
        var converter = new TicketUserConverterImpl();
        var repository = new TicketUserRepositoryImpl(mapper, cipher, converter);
        var buyer = new TicketUser(11L, 1L, "A", 2, "EXAMPLE", "***", null);
        var po = converter.toPO(buyer, cipher);
        when(mapper.selectList(any())).thenAnswer(call -> {
            LambdaQueryWrapper<?> query = call.getArgument(0);
            String sql = query.getSqlSegment();
            assertTrue(sql.contains("user_id") && sql.contains("id IN"));
            assertTrue(query.getParamNameValuePairs().values().containsAll(List.of(1L, 11L)));
            return List.of(po);
        });
        assertEquals(List.of(buyer), repository.listByUserIdAndIds(1L, List.of(11L)));
        doReturn(List.of(po)).when(mapper).selectList(any());
        assertEquals(List.of(buyer), repository.listByUserId(1L));
        when(mapper.selectById(11L)).thenReturn(po);
        assertEquals(buyer, repository.findById(11L).orElseThrow());
        when(mapper.selectCount(any())).thenReturn(1L);
        assertEquals(1, repository.countByUserId(1L));
        repository.save(buyer);
        verify(mapper).insert(any(TicketUserPO.class));
        when(mapper.delete(any())).thenReturn(1);
        assertEquals(1, repository.deleteByIdAndUserId(11L, 1L));
    }
}
