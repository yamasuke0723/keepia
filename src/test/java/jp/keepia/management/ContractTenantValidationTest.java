package jp.keepia.management;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import jp.keepia.domain.CustomerStatus;
import jp.keepia.domain.ServiceStatus;
import jp.keepia.domain.TenantStatus;
import jp.keepia.domain.UserRole;
import jp.keepia.management.ManagementStore.CalendarRow;
import jp.keepia.management.ManagementStore.CustomerRow;
import jp.keepia.management.ManagementStore.ServiceRow;
import jp.keepia.management.ManagementStore.TenantRow;
import jp.keepia.security.AccessPolicy;
import jp.keepia.security.AccountPrincipal;

/**
 * MT-06 の契約登録について、所属の検証とエラー応答を確認します。
 * <p>
 * Controller、Service、AccessPolicyにプロジェクトの実装を使用します。
 * 認証済みの管理者とStoreをテスト用に用意し、外部通信やDB接続は行いません。
 * SQL、画面の描画、ログイン処理、セキュリティフィルターは対象外です。
 */
class ContractTenantValidationTest {
	
	private static final String ERROR_MESSAGE = "有効な自社顧客・サービス・カレンダーを選んでください。";
	private static final LocalDate START = LocalDate.of(2028, 1, 1);
	private static final LocalDate END = LocalDate.of(2028, 12, 31);
	private static final int TARGET_MINUTES = 60;
	
	private final UUID adminId = UUID.randomUUID();
	private final UUID tenantA = UUID.randomUUID();
	private final UUID tenantB = UUID.randomUUID();
	private final UUID customerA = UUID.randomUUID();
	private final UUID customerB = UUID.randomUUID();
	private final UUID serviceA = UUID.randomUUID();
	private final UUID serviceB = UUID.randomUUID();
	private final UUID calendarA = UUID.randomUUID();
	private final UUID calendarB = UUID.randomUUID();
	private final ManagementStore store = mock(ManagementStore.class);
	private MockMvc mvc;
	
	/** A社の管理者と、A社とB社に所属するデータを用意します。 */
	@BeforeEach
	void setUp() {
		registerTestData(tenantA, customerA, serviceA, calendarA, "A");
		registerTestData(tenantB, customerB, serviceB, calendarB, "B");
		
		AccountPrincipal admin = mock(AccountPrincipal.class);
		when(admin.getUserId()).thenReturn(adminId);
		when(admin.getRole()).thenReturn(UserRole.ADMIN);
		when(admin.getTenantId()).thenReturn(tenantA);
		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(new TestingAuthenticationToken(admin, null, UserRole.ADMIN.authority()));
		SecurityContextHolder.setContext(context);
		
		ManagementService service = new ManagementService(store, new AccessPolicy(), mock(PasswordEncoder.class));
		mvc = MockMvcBuilders.standaloneSetup(new ManagementController(service))
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
				.build();
	}
	
	/** 後続のテストに認証情報が残らないようにします。 */
	@AfterEach
	void clearAuthentication() {
		SecurityContextHolder.clearContext();
	}
	
	/** 自社の有効なデータを指定した場合は、保存処理を1回呼ぶことを確認します。 */
	@Test
	@DisplayName("正常系全項目がA社なら保存を1回依頼して一覧へ戻る")
	void acceptsOwnContract() throws Exception {
		submitContract(customerA, serviceA, calendarA)
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/manage/tenants/" + tenantA + "/contracts"));
		verify(store).insertContract(any(UUID.class), any(UUID.class), eq(tenantA),
				eq(customerA), eq(serviceA), eq(START), eq(END), eq(TARGET_MINUTES),
				eq(calendarA), eq(adminId));
	}
	
	/** 顧客のみB社に所属する場合の検証です。 */
	@Test
	@DisplayName("MT-06 顧客だけがB社なら400を返して保存しない")
	void rejectsOtherTenantCustomer() throws Exception {
		assertRejected(customerB, serviceA, calendarA);
		verify(store).findCustomerByTenantIdAndId(tenantA, customerB);
	}
	
	/** サービスのみB社に所属する場合の検証です。 */
	@Test
	@DisplayName("MT-06-B サービスだけがB社なら400を返して保存しない")
	void rejectsOtherTenantService() throws Exception {
		assertRejected(customerA, serviceB, calendarA);
		verify(store).findServiceByTenantIdAndId(tenantA, serviceB);
	}
	
	/** 営業時間版のみB社に所属する場合の検証です。 */
	@Test
	@DisplayName("MT-06-C 営業時間版だけがB社なら400を返して保存しない")
	void rejectsOtherTenantCalendar() throws Exception {
		assertRejected(customerA, serviceA, calendarB);
		verify(store).findCalendarVersionByTenantIdAndId(tenantA, calendarB);
	}
	
	/**
	 * 会社と各IDの組み合わせが一致する場合だけ、モックがデータを返すようにします。
	 * 一致しない組み合わせにはMockitoが空のOptionalを返します。
	 * 
	 * @param tenantId 保守会社IDです。
	 * @param customerId 顧客IDです。
	 * @param serviceId サービスIDです。
	 * @param calendarId 営業時間版IDです。
	 * @param suffix 会社を区別する末尾の文字です。
	 */
	private void registerTestData(UUID tenantId, UUID customerId, UUID serviceId,
			UUID calendarId, String suffix) {
		when(store.findTenantById(tenantId)).thenReturn(Optional.of(
				new TenantRow(tenantId, "MT02保守" + suffix, TenantStatus.ACTIVE, 0)));
		when(store.findCustomerByTenantIdAndId(tenantId, customerId)).thenReturn(Optional.of(
				new CustomerRow(customerId, tenantId, "MT02顧客" + suffix,
						null, null, CustomerStatus.ACTIVE, 0)));
		when(store.findServiceByTenantIdAndId(tenantId, serviceId)).thenReturn(Optional.of(
				new ServiceRow(serviceId, tenantId, "MT02サービス" + suffix, ServiceStatus.ACTIVE, 0)));
		when(store.findCalendarVersionByTenantIdAndId(tenantId, calendarId)).thenReturn(Optional.of(
				new CalendarRow(calendarId, tenantId, "MT02標準" + suffix, 1)));
	}
	
	/**
	 * MockMvc内で、A社の新規契約登録を実行します。
	 * 
	 * @param customerId 顧客IDです。
	 * @param serviceId サービスIDです。
	 * @param calendarId 営業時間版IDです。
	 * @return 応答を検証するためのオブジェクトです。
	 * @throws Exception 模擬リクエストの処理に失敗した場合です。
	 */
	private ResultActions submitContract(UUID customerId, UUID serviceId, UUID calendarId)
			throws Exception {
		return mvc.perform(post("/manage/tenants/{tenantId}/contracts", tenantA)
				.param("customerId", customerId.toString())
				.param("serviceId", serviceId.toString())
				.param("calendarId", calendarId.toString())
				.param("startsOn", START.toString())
				.param("endsOn", END.toString())
				.param("targetMinutes", Integer.toString(TARGET_MINUTES)));
	}
	
	/**
	 * 入力エラーの応答とメッセージ、保存処理が呼ばれていないことを確認します。
	 * 
	 * @param customerId 顧客IDです。
	 * @param serviceId サービスIDです。
	 * @param calendarId 営業時間版IDです。
	 * @throws Exception 模擬リクエストの処理に失敗した場合です。
	 */
	private void assertRejected(UUID customerId, UUID serviceId, UUID calendarId)
			throws Exception {
		submitContract(customerId, serviceId, calendarId)
				.andExpect(status().isBadRequest())
				.andExpect(view().name("management/error"))
				.andExpect(model().attribute("message", ERROR_MESSAGE));
		verify(store, never()).insertContract(any(), any(), any(), any(), any(),
				any(), any(), anyInt(), any(), any());
	}
}
