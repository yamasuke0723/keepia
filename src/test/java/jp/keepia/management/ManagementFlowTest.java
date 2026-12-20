package jp.keepia.management;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import jp.keepia.domain.UserRole;
import jp.keepia.management.ManagementStore.ContractRow;
import jp.keepia.security.AccessScope;

/**
 * 契約の登録・改訂をPostgreSQLで、保守会社登録のPOSTへの応答を
 * MockMvcで検証する結合テストです。
 * <p>
 * Springのtestプロファイルでアプリケーションを起動します。
 * 契約の2テストはそれぞれトランザクション内でデータを準備し、テスト終了時にロールバックします。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ManagementFlowTest {
	
	/** 管理操作を実行するサービスです。 */
	@Autowired
	private ManagementService service;
	
	/** 管理情報を読み書きするデータアクセス部品です。 */
	@Autowired
	private ManagementStore store;
	
	/** テストデータの準備とDBの状態確認に使用するテンプレートです。 */
	@Autowired
	private JdbcTemplate jdbc;
	
	/** 管理画面へのHTTPリクエストを検証するテスト用クライアントです。 */
	@Autowired
	private MockMvc mockMvc;
	
	/**
	 * 同じ保守会社の顧客・サービス・営業時間版を用意し、契約と初版を同時に登録できることを検証します。
	 * <p>
	 * 登録後に遅延制約を即時検査し、初版の版番号が1であることを確認します。
	 * 開始日と目標応答時間を変更した後、版番号が2、目標応答時間が45分となり、
	 * 現行版IDが切り替わって契約に属する版が2件残ることを確認します。
	 */
	@Test
	@DisplayName("契約と初版を登録し、改訂後は第2版を現行版として参照する")
	@Transactional
	void createsAndRevisesContract() {
		UUID tenantId = UUID.randomUUID();
		UUID adminId = UUID.randomUUID();
		UUID customerId = UUID.randomUUID();
		UUID serviceId = UUID.randomUUID();
		
		insertContractTestData(tenantId, adminId, customerId, serviceId);
		AccessScope admin = new AccessScope(adminId, tenantId, null, UserRole.ADMIN, 0);
		service.createCalendar(admin, tenantId, "標準営業時間",
				LocalTime.of(9, 0), LocalTime.of(18, 0));
		UUID calendarId = store.findCalendarVersionsByTenantId(tenantId).getFirst().id();
		
		service.createContract(admin, tenantId, customerId, serviceId, calendarId,
				LocalDate.of(2027, 1, 1), null, 60);
		jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
		ContractRow first = store.findContractsByTenantId(tenantId).getFirst();
		assertThat(first.revision()).isEqualTo(1);
		
		service.reviseContract(admin, tenantId, first.id(), first.version(), calendarId,
				LocalDate.of(2027, 2, 1), null, 45);
		ContractRow revised = store.findContractsByTenantId(tenantId).getFirst();
		
		assertThat(revised.revision()).isEqualTo(2);
		assertThat(revised.currentVersionId()).isNotEqualTo(first.currentVersionId());
		assertThat(revised.targetMinutes()).isEqualTo(45);
		
		Integer versions = jdbc.queryForObject("""
				SELECT COUNT(*) FROM contract_versions
				WHERE tenant_id = ? AND contract_id = ?
				""", Integer.class, tenantId, first.id());
		assertThat(versions).isEqualTo(2);
	}
	
	/**
	 * 同じ保守会社・顧客・サービスの組み合わせで、有効な契約の期間が重なる場合を検証します。
	 * <p>
	 * 1月から12月までの契約を登録した後、同年6月開始の契約を追加すると、
	 * データベースの制約違反がDataIntegrityViolationExceptionとして
	 * 通知されることを確認します。
	 */
	@Test
	@DisplayName("同じ顧客・サービスで期間が重なる有効契約の登録を拒否する")
	@Transactional
	void rejectsOverlappingActiveContracts() {
		UUID tenantId = UUID.randomUUID();
		UUID adminId = UUID.randomUUID();
		UUID customerId = UUID.randomUUID();
		UUID serviceId = UUID.randomUUID();
		
		insertContractTestData(tenantId, adminId, customerId, serviceId);
		AccessScope admin = new AccessScope(adminId, tenantId, null, UserRole.ADMIN, 0);
		service.createCalendar(admin, tenantId, "標準",
				LocalTime.of(9, 0), LocalTime.of(18, 0));
		UUID calendarId = store.findCalendarVersionsByTenantId(tenantId).getFirst().id();
		service.createContract(admin, tenantId, customerId, serviceId, calendarId,
				LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), 60);
		
		assertThatThrownBy(() -> service.createContract(admin, tenantId, customerId,
				serviceId, calendarId, LocalDate.of(2027, 6, 1),
				LocalDate.of(2028, 5, 31), 60))
				.isInstanceOf(DataIntegrityViolationException.class);
	}
	
	/**
	 * CSRFトークンを送信しない場合にHTTP 403が返ることを確認します。
	 * 
	 * @throws Exception テストリクエストの処理に失敗した場合です。
	 */
	@Test
	@DisplayName("CSRFトークンを送信しない保守会社登録のPOSTに403を返す")
	void rejectsPostWithoutCsrf() throws Exception {
		MvcResult loginPage = mockMvc.perform(get("/login"))
				.andExpect(status().isOk())
				.andReturn();
		
		MockHttpSession session = 
				(MockHttpSession)loginPage.getRequest().getSession(false);
		assertThat(session).isNotNull();
		
		mockMvc.perform(post("/manage/tenants")
					.session(session)
					.param("name", "会社"))
				.andExpect(status().isForbidden());
	}
	
	/**
	 * 契約が参照する保守会社・顧客・サービスと、契約版の登録者となる管理者を
	 * データベースに登録します。
	 * <p>
	 * 管理者・顧客・サービスを指定した保守会社に所属させ、各テストで
	 * 同じ所属範囲の契約を作成できるようにします。
	 * 
	 * @param tenantId 操作対象のテナントIDです。
	 * @param adminId テストデータに使用する管理者のIDです。
	 * @param customerId 関連する顧客のIDです。
	 * @param serviceId 契約対象サービスのIDです。
	 */
	private void insertContractTestData(UUID tenantId, UUID adminId, UUID customerId, UUID serviceId) {
		jdbc.update("INSERT INTO tenants(id, name) VALUES (?, ?)", tenantId, "テスト会社");
		jdbc.update("""
				INSERT INTO app_users(id, tenant_id, email, display_name, role,
					status, password_hash)
				VALUES (?, ?, ?, '管理者', 'ADMIN', 'ACTIVE', 'test-hash') 
				""", adminId, tenantId, "admin-" + adminId + "@example.com");
		jdbc.update("""
				INSERT INTO customers(id, tenant_id, name, contact_email)
				VALUES (?, ?, 'テスト顧客', ?)
				""", customerId, tenantId, "contact-" + customerId + "@example.com");
		jdbc.update("INSERT INTO services(id, tenant_id, name) VALUES (?, ?, 'テストサービス')",
				serviceId, tenantId);
	}
}
