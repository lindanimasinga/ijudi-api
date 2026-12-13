package io.curiousoft.izinga.ordermanagement.stores;

import com.google.firebase.auth.FirebaseAuth;
import io.curiousoft.izinga.commons.model.*;
import io.curiousoft.izinga.commons.repo.StoreRepository;
import io.curiousoft.izinga.commons.repo.UserProfileRepo;
import io.curiousoft.izinga.usermanagement.referral.ReferralCodeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.DayOfWeek;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ONB-EWALLET-01b REQ-02 — StoreService email normalization
 *
 * Verifies that blank emailAddress on StoreProfile is normalised to null in both
 * StoreService.create() and StoreService.update(), per REQ-02:
 * - blank emailAddress on create → stored as null
 * - blank emailAddress on update → stored as null
 * - null emailAddress unchanged (no NPE)
 * - valid emailAddress unchanged
 */
@ExtendWith(MockitoExtension.class)
class StoreServiceEmailNormalizationTest {

    private static final String MAIN_PAY_ACCOUNT = "123456";

    private StoreService storeService;

    @Mock private StoreRepository storeRepository;
    @Mock private UserProfileRepo userProfileRepo;
    @Mock private ApplicationEventPublisher applicationEventPublisher;
    @Mock private ReferralCodeService referralCodeService;
    @Mock private StoreAgreementAuditRepository storeAgreementAuditRepository;
    @Mock private StoreTierChangeAuditRepository storeTierChangeAuditRepository;
    @Mock private FirebaseAuth firebaseAuth;

    @BeforeEach
    void setUp() {
        storeService = new StoreService(
                storeRepository, userProfileRepo, MAIN_PAY_ACCOUNT, 0.1,
                applicationEventPublisher, referralCodeService,
                storeAgreementAuditRepository, storeTierChangeAuditRepository, firebaseAuth);
    }

    private UserProfile ownerProfile(String id) {
        UserProfile u = new UserProfile(id, UserProfile.SignUpReason.BUY,
                "address", "https://img.url", "0812815707", ProfileRoles.STORE_ADMIN);
        u.setId(id);
        u.setIcaAccepted(true);
        // Owner has a valid bank so STORE-BANK-01 fallback won't throw
        Bank bank = new Bank();
        bank.setAccountId("1234567890");
        bank.setName("FNB");
        bank.setBranchCode("250655");
        bank.setPhone("0800123456");
        bank.setType(BankAccType.CHEQUE);
        u.setBank(bank);
        return u;
    }

    private StoreProfile storeProfile(String ownerId, String emailAddress) {
        ArrayList<BusinessHours> bh = new ArrayList<>();
        bh.add(new BusinessHours(DayOfWeek.MONDAY, new Date(), new Date()));
        StoreProfile s = new StoreProfile(StoreType.FOOD, "Test Store", "test-email-norm",
                "1 Test St", "https://img.url", "0812815707",
                Collections.singletonList("food"), bh, ownerId, null);
        s.setIcaAccepted(true);
        s.setEmailAddress(emailAddress);
        return s;
    }

    // -----------------------------------------------------------------------
    // create(): blank emailAddress → null
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("create: blank emailAddress is normalised to null before persisting — AC-07")
    void create_blankEmailAddress_normalisedToNull() throws Exception {
        // ONB-EWALLET-01b REQ-02 / AC-07
        UserProfile owner = ownerProfile("owner-email-01");
        StoreProfile store = storeProfile("owner-email-01", "");
        when(userProfileRepo.findById("owner-email-01")).thenReturn(Optional.of(owner));
        when(storeRepository.findByOwnerId("owner-email-01")).thenReturn(null);
        when(storeRepository.save(any(StoreProfile.class))).thenAnswer(inv -> inv.getArgument(0));

        storeService.create(store);

        assertNull(store.getEmailAddress(),
            "Blank emailAddress must be normalised to null by StoreService.create()");
    }

    @Test
    @DisplayName("create: null emailAddress remains null — no NPE")
    void create_nullEmailAddress_remainsNull() throws Exception {
        // ONB-EWALLET-01b REQ-02: null is a valid state, must not cause NPE
        UserProfile owner = ownerProfile("owner-email-02");
        StoreProfile store = storeProfile("owner-email-02", null);
        when(userProfileRepo.findById("owner-email-02")).thenReturn(Optional.of(owner));
        when(storeRepository.findByOwnerId("owner-email-02")).thenReturn(null);
        when(storeRepository.save(any(StoreProfile.class))).thenAnswer(inv -> inv.getArgument(0));

        storeService.create(store);

        assertNull(store.getEmailAddress(), "Null emailAddress must remain null — no NPE");
    }

    @Test
    @DisplayName("create: valid emailAddress stored unchanged")
    void create_validEmailAddress_storedUnchanged() throws Exception {
        // ONB-EWALLET-01b REQ-02: valid email must pass through
        UserProfile owner = ownerProfile("owner-email-03");
        StoreProfile store = storeProfile("owner-email-03", "store@example.com");
        when(userProfileRepo.findById("owner-email-03")).thenReturn(Optional.of(owner));
        when(storeRepository.findByOwnerId("owner-email-03")).thenReturn(null);
        when(storeRepository.save(any(StoreProfile.class))).thenAnswer(inv -> inv.getArgument(0));

        storeService.create(store);

        assertEquals("store@example.com", store.getEmailAddress(),
            "Valid emailAddress must be stored unchanged by StoreService.create()");
    }

    // -----------------------------------------------------------------------
    // update(): blank emailAddress → null
    // -----------------------------------------------------------------------

    @Test
    @DisplayName("update: blank emailAddress is normalised to null before persisting — AC-08")
    void update_blankEmailAddress_normalisedToNull() throws Exception {
        // ONB-EWALLET-01b REQ-02 / AC-08
        StoreProfile incoming = storeProfile("owner-email-04", "");
        StoreProfile persisted = storeProfile("owner-email-04", "old@example.com");
        persisted.setId("store-upd-01");
        when(storeRepository.findById("store-upd-01")).thenReturn(Optional.of(persisted));
        when(storeRepository.save(any(StoreProfile.class))).thenAnswer(inv -> inv.getArgument(0));

        storeService.update("store-upd-01", incoming);

        assertNull(incoming.getEmailAddress(),
            "Blank emailAddress must be normalised to null by StoreService.update()");
    }

    @Test
    @DisplayName("update: null emailAddress remains null — no NPE")
    void update_nullEmailAddress_remainsNull() throws Exception {
        // ONB-EWALLET-01b REQ-02: null is valid, must not cause NPE
        StoreProfile incoming = storeProfile("owner-email-05", null);
        StoreProfile persisted = storeProfile("owner-email-05", "old@example.com");
        persisted.setId("store-upd-02");
        when(storeRepository.findById("store-upd-02")).thenReturn(Optional.of(persisted));
        when(storeRepository.save(any(StoreProfile.class))).thenAnswer(inv -> inv.getArgument(0));

        storeService.update("store-upd-02", incoming);

        assertNull(incoming.getEmailAddress(), "Null emailAddress must remain null — no NPE");
    }

    @Test
    @DisplayName("update: valid emailAddress stored unchanged")
    void update_validEmailAddress_storedUnchanged() throws Exception {
        // ONB-EWALLET-01b REQ-02: valid email must pass through
        StoreProfile incoming = storeProfile("owner-email-06", "new@example.com");
        StoreProfile persisted = storeProfile("owner-email-06", "old@example.com");
        persisted.setId("store-upd-03");
        when(storeRepository.findById("store-upd-03")).thenReturn(Optional.of(persisted));
        when(storeRepository.save(any(StoreProfile.class))).thenAnswer(inv -> inv.getArgument(0));

        storeService.update("store-upd-03", incoming);

        assertEquals("new@example.com", incoming.getEmailAddress(),
            "Valid emailAddress must be stored unchanged by StoreService.update()");
    }
}
