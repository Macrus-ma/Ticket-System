package com.ticket.user.service.impl.account;

import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.user.converter.account.TicketUserConverterImpl;
import com.ticket.user.dto.command.account.CreateTicketUserCommand;
import com.ticket.user.entity.account.TicketUser;
import com.ticket.user.repository.account.TicketUserRepository;
import com.ticket.user.security.account.AesGcmCipher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.Optional;
import java.util.List;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TicketUserServiceImplTest {

    private final TicketUserRepository repository = mock(TicketUserRepository.class);
    private final TicketUserServiceImpl service = new TicketUserServiceImpl(repository);
    private final CreateTicketUserCommand buyer = new CreateTicketUserCommand(" 示例 ", 1, "ABC0000001234", null);

    @Test
    void selectsOnlyOwnedBuyersInSeatOrder() {
        var first = new TicketUser(11L, 1L, "A", 2, "AA", "**", null);
        var second = new TicketUser(12L, 1L, "B", 2, "BB", "**", null);
        var ids = List.of(12L, 11L);
        when(repository.listByUserIdAndIds(1L, ids)).thenReturn(List.of(first, second));
        assertEquals(List.of(second, first), service.listSelected(1L, ids));
        assertThrows(BusinessException.class, () -> service.listSelected(1L, List.of(12L, 12L)));
        assertThrows(BusinessException.class, () -> service.listSelected(2L, ids));
        assertThrows(BusinessException.class, () -> service.listSelected(1L, List.of(11L, 42L)));
        verify(repository, never()).listByUserId(any());
    }

    @AfterEach
    void cleanup() {
        UserContext.clear();
    }

    @Test
    void encryptsOnlyAtPersistenceBoundary() {
        UserContext.set(new CurrentUser(1L, "USER", null, "s"));
        var user = service.create(buyer);
        verify(repository).save(user);
        assertEquals("ABC******1234", user.idMasked());
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        var cipher = AesGcmCipher.fromBase64(Base64.getEncoder().encodeToString(key));
        var converter = new TicketUserConverterImpl();
        var po = converter.toPO(user, cipher);
        assertFalse(po.getIdNumber().contains(buyer.idNumber()));
        assertEquals(user, converter.toDomain(po, cipher));
        po.setIdNumber("invalid");
        assertThrows(BusinessException.class, () -> converter.toDomain(po, cipher));
        assertThrows(IllegalStateException.class, () -> AesGcmCipher.fromBase64(""));
    }

    @Test
    void enforcesQuotaAndScopesDeleteToCaller() {
        UserContext.set(new CurrentUser(1L, "USER", null, "s"));
        when(repository.countByUserId(1L)).thenReturn(10);
        assertThrows(BusinessException.class, () -> service.create(buyer));
        verify(repository, never()).save(any());
        assertThrows(BusinessException.class, () -> service.delete(42L));
        verify(repository).deleteByIdAndUserId(42L, 1L);
    }

    @Test
    void ownListAndInternalLookupShareTheSameOwner() {
        UserContext.set(new CurrentUser(2L, "USER", null, "s"));
        var person = service.create(new CreateTicketUserCommand("乙", 2, "AB123456", " 13900000000 "));
        assertEquals("13900000000", person.mobile());
        assertEquals(2L, person.userId());
        when(repository.listByUserId(2L)).thenReturn(List.of(person));
        when(repository.findById(person.id())).thenReturn(Optional.of(person));
        assertEquals(List.of(person), service.listMine());
        assertEquals(service.listMine(), service.listByUserId(2L));
        assertEquals(person, service.getById(person.id()));
        assertThrows(BusinessException.class, () -> service.getById(-1L));
        when(repository.deleteByIdAndUserId(person.id(), 2L)).thenReturn(1);
        service.delete(person.id());
        verify(repository).deleteByIdAndUserId(person.id(), 2L);
    }
}
