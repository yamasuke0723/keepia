package jp.keepia.management;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import jp.keepia.domain.ContractStatus;
import jp.keepia.domain.CustomerStatus;
import jp.keepia.domain.ServiceStatus;
import jp.keepia.domain.TenantStatus;
import jp.keepia.domain.UserRole;
import jp.keepia.domain.UserStatus;

/**
 * {@link JdbcTemplate} を使用して、管理機能に関する
 * データベース操作を行うRepositoryクラスです。
 * <p>
 * テナント、利用者、顧客、サービス、営業カレンダーおよび契約の
 * 登録、取得、更新処理を行います。
 * テナントに所属する情報は、テナントIDを条件に含めて取得・更新します。
 * <p>
 * 更新処理ではバージョン番号を使用した楽観的ロックを行います。
 * 更新件数を呼び出し元に返すことで、更新対象の不存在や
 * 更新競合を検出できるようにします。
 * <p>
 * 業務上の入力値検証、権限の確認及び複数の処理にまたがる
 * トランザクション管理は、呼び出し元の責務とします。
 */
@Repository
public class ManagementStore {
	
	/**
	 * テナント情報を保持するレコードクラスです。
	 * 
	 * @param id テナントIDです。
	 * @param name テナント名です。
	 * @param status テナントの状態です。
	 * @param version 楽観的ロックに使用するバージョン番号です。
	 */
	public record TenantRow(UUID id, String name, TenantStatus status, long version) {}
	
	/**
	 * 利用者情報を保持するレコードクラスです。
	 *
	 * @param id 利用者IDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param customerId 関連する顧客IDです。
	 * @param email メールアドレスです。
	 * @param displayName 表示名です。
	 * @param role 利用者の権限です。
	 * @param status 利用者の状態です。
	 * @param version 楽観的ロックに使用するバージョン番号です。
	 */
	public record UserRow(UUID id, UUID tenantId, UUID customerId, String email,
			String displayName, UserRole role, UserStatus status, long version) {}
	
	/**
	 * 顧客情報を保持するレコードクラスです。
	 *
	 * @param id 顧客IDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param name 顧客名です。
	 * @param contactEmail 連絡先メールアドレスです。
	 * @param contactPhone 連絡先電話番号です。
	 * @param status 顧客の状態です。
	 * @param version 楽観的ロックに使用するバージョン番号です。
	 */
	public record CustomerRow(UUID id, UUID tenantId, String name,
			String contactEmail, String contactPhone, CustomerStatus status, long version) {}
	
	/**
	 * サービス情報を保持するレコードクラスです。
	 *
	 * @param id サービスIDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param name サービス名です。
	 * @param status サービスの状態です。
	 * @param version 楽観的ロックに使用するバージョン番号です。
	 */
	public record ServiceRow(UUID id, UUID tenantId, String name, ServiceStatus status, long version) {}
	
	/**
	 * 営業カレンダーのバージョン情報を保持するレコードクラスです。
	 *
	 * @param id 営業カレンダーのバージョンIDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param name 営業カレンダー名です。
	 * @param revision 営業カレンダーの改訂番号です。
	 */
	public record CalendarRow(UUID id, UUID tenantId, String name, int revision) {}
	
	/**
	 * 契約情報と現在適用されている契約バージョンの情報を
	 * 保持するレコードクラスです。
	 * <p>
	 * revisionは契約内容の改訂履歴を管理するための番号であり、
	 * versionは更新競合を検出するための番号です。
	 *
	 * @param id 契約IDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param customerId 契約先の顧客IDです。
	 * @param serviceId 契約対象のサービスIDです。
	 * @param startsOn 契約開始日です。
	 * @param endsOn 契約終了日です。
	 * @param status 契約の状態です。
	 * @param currentVersionId 現在適用されている契約バージョンIDです。
	 * @param revision 契約の改訂番号です。
	 * @param targetMinutes 契約で定められた目標時間（分）です。
	 * @param calendarVersionId 適用する営業カレンダーのバージョンIDです。
	 * @param version 楽観的ロックに使用するバージョン番号です。
	 */
	public record ContractRow(UUID id, UUID tenantId, UUID customerId, UUID serviceId,
			LocalDate startsOn, LocalDate endsOn, ContractStatus status, UUID currentVersionId,
			int revision, int targetMinutes, UUID calendarVersionId, long version) {}
	
	/** データベース操作に使用するJdbcTemplateです。 */
	private final JdbcTemplate jdbc;
	
	/**
	 * 管理機能のデータベース操作クラスを生成します。
	 * 
	 * @param jdbc データベース操作に使用するJdbcTemplateです。
	 */
	public ManagementStore(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}
	
	/** テナント情報の取得結果をTenantRowに変換するマッパーです。 */
	private static final RowMapper<TenantRow> TENANT = (rs, row) ->
			new TenantRow(readId(rs), rs.getString("name"), 
					TenantStatus.valueOf(rs.getString("status")), rs.getLong("version"));
	
	/** 利用者情報の取得結果をUserRowに変換するマッパーです。 */
	private static final RowMapper<UserRow> USER = (rs, row) ->
			new UserRow(readId(rs), readUuid(rs, "tenant_id"), readUuid(rs, "customer_id"),
					rs.getString("email"), rs.getString("display_name"),
					UserRole.valueOf(rs.getString("role")), UserStatus.valueOf(rs.getString("status")), rs.getLong("version"));
	
	/** 顧客情報の取得結果をCustomerRowに変換するマッパーです。 */		
	private static final RowMapper<CustomerRow> CUSTOMER = (rs, row) ->
			new CustomerRow(readId(rs), readUuid(rs, "tenant_id"), rs.getString("name"),
					rs.getString("contact_email"), rs.getString("contact_phone"),
					CustomerStatus.valueOf(rs.getString("status")), rs.getLong("version"));
	
	/** サービス情報の取得結果をServiceRowに変換するマッパーです。 */		
	private static final RowMapper<ServiceRow> SERVICE = (rs, row) ->
			new ServiceRow(readId(rs), readUuid(rs, "tenant_id"), rs.getString("name"),
					ServiceStatus.valueOf(rs.getString("status")), rs.getLong("version"));
	
	/** 営業カレンダー情報の取得結果をCalendarRowに変換するマッパーです。 */		
	private static final RowMapper<CalendarRow> CALENDAR = (rs, row) ->
			new CalendarRow(readId(rs), readUuid(rs, "tenant_id"), rs.getString("name"),
					rs.getInt("revision"));
		
	/** 契約情報と契約バージョンの取得結果をContractRowに変換するマッパーです。 */		
	private static final RowMapper<ContractRow> CONTRACT = (rs, row) ->
			new ContractRow(readId(rs), readUuid(rs, "tenant_id"), readUuid(rs, "customer_id"),
					readUuid(rs, "service_id"), rs.getObject("starts_on", LocalDate.class),
					rs.getObject("ends_on", LocalDate.class), ContractStatus.valueOf(rs.getString("status")),
					readUuid(rs, "current_version_id"), rs.getInt("revision"),
					rs.getInt("target_minutes"), readUuid(rs, "calendar_version_id"),
					rs.getLong("version"));
	
	/**
	 * 契約情報の取得に使用する共通SQLです。
	 * <p>
	 * 契約ID、テナントID及び現在の契約バージョンIDを結合条件とし、
	 * 対象契約に属する現在の契約バージョンのみを取得します。
	 * 現在の契約バージョンに対応するレコードが存在しない契約は、
	 * 取得対象に含まれません。		
	 */
	private static final String CONTRACT_SELECT = """
			SELECT c.id, c.tenant_id, c.customer_id, c.service_id, c.starts_on, c.ends_on,
				c.status, c.current_version_id, cv.revision, cv.target_minutes,
				cv.calendar_version_id, c.version
			FROM contracts c
			JOIN contract_versions cv ON cv.tenant_id = c.tenant_id
				AND cv.contract_id = c.id AND cv.id = c.current_version_id
			""";

	/**
	 * 結果セットのidカラムをUUIDで取得します。
	 * 
	 * @param rs 現在行を指す結果セットです。
	 * @return idカラムの値を返します。
	 * @throws SQLException カラムの取得に失敗した場合です。
	 */
	private static UUID readId(ResultSet rs) throws SQLException {
		return readUuid(rs, "id");
	}
	
	/**
	 * 指定されたカラムの値をUUID型で取得します。
	 * 
	 * @param rs 現在行を指す結果セットです。
	 * @param column 取得対象のカラム名です。
	 * @return UUIDのカラム値を返します。SQLのNULLはnullとして返します。
	 * @throws SQLException カラムの取得または型変換に失敗した場合です。
	 */
	private static UUID readUuid(ResultSet rs, String column) throws SQLException {
		return rs.getObject(column, UUID.class);
	}
	
	/**
	 * 単一レコードの取得を想定した問い合わせ結果をOptionalに変換します。
	 * <p>
	 * 複数件の結果g阿存在する場合は先頭要素のみを返します。
	 * 本メソッドでは取得結果の一意生を検証しません。
	 * 
	 * @param <T> 取得結果の要素の型です。
	 * @param rows 問い合わせ結果の一覧です。
	 * @return 先頭要素を保持するOptionalを返します。
	 *          取得結果g阿存在しない場合は空のOptionalを返します。
	 */
	private static <T> Optional<T> findFirstRow(List<T> rows) {
		return rows.stream().findFirst();
	}
	
	/**
	 * すべてのテナント情報を取得します。
	 * 
	 * @return テナント情報の一覧を返します。
	 */
	public List<TenantRow> findAllTenants() {
		return jdbc.query("SELECT id, name, status, version FROM tenants ORDER BY name, id", TENANT);
	}
	
	/**
	 * 指定されたテナント情報を取得します。
	 * 
	 * @param tenantId 取得対象のテナントIDです。
	 * @return 該当するテナント情報を返します。
	 * 			存在しない場合は空のOptionalを返します。
	 */
	public Optional<TenantRow> findTenantById(UUID tenantId) {
		return findFirstRow(jdbc.query("SELECT id, name, status, version FROM tenants WHERE id = ?",
				TENANT, tenantId));
	}
	
	/**
	 * 新規テナントをACTIVEの状態で登録します。
	 * 
	 * @param id 登録するテナントIDです。
	 * @param name テナント名です。
	 */
	public  void insertTenant(UUID id, String name) {
		jdbc.update("INSERT INTO tenants(id, name, status) VALUES (?, ?, ?)",
				id, name, TenantStatus.ACTIVE.name());
	}
	
	/**
	 * 指定されたテナントの名称を変更します。
	 * 
	 * @param id 更新対象のテナントIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param name 変更後のテナント名です。
	 * @return 更新に成功した場合は1、対象が存在しない場合
	 * 			またはバージョン番号が一致しない場合は0を返します。
	 */
	public int renameTenant(UUID id, long version, String name) {
		return jdbc.update("""
				UPDATE tenants SET name = ?, updated_at = CURRENT_TIMESTAMP, version = version + 1
				WHERE id = ? AND version = ?
				""", name, id, version);
	}
	
	/**
	 * 指定されたテナントの状態を変更します。
	 * 
	 * @param id 更新対象のテナントIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 変更後の状態です。
	 * @return 更新に成功した場合は1、対象が存在しない場合
	 * 			またはバージョン番号が一致しない場合は0を返します。
	 */
	public int setTenantStatus(UUID id, long version, TenantStatus status) {
		return jdbc.update("""
				UPDATE tenants SET status = ?, updated_at = CURRENT_TIMESTAMP, version = version + 1
				WHERE id = ? AND version = ?
				""", status.name(), id, version);
	}
	
	/**
	 * 指定されたテナントに所属する利用者情報を取得します。
	 * 
	 * @param tenantId 取得対象のテナントIDです。
	 * @return 利用者情報の一覧を返します。
	 */
	public List<UserRow> findUsersByTenantId(UUID tenantId) {
		return jdbc.query("""
				SELECT id, tenant_id, customer_id, email, display_name, role, status, version
				FROM app_users WHERE tenant_id = ? ORDER BY display_name, id
				""", USER, tenantId);
	}
	
	/**
	 * 指定されたテナントに所属する個別の利用者情報を取得します。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param userId 取得対象の利用者IDです。
	 * @return 該当する利用者情報を返します。
	 * 			存在しない場合は空のOptionalを返します。
	 */
	public Optional<UserRow> findUserByTenantIdAndId(UUID tenantId, UUID userId) {
		return findFirstRow(jdbc.query("""
				SELECT id, tenant_id, customer_id, email, display_name, role, status, version
				FROM app_users WHERE tenant_id = ? AND id = ?
				""", USER, tenantId, userId));
	}
	
	/**
	 * 指定されたメールアドレスが登録されているかを判定します。
	 * <p>
	 * テナント及び利用者の状態を限定せず、
	 * すべての利用者を対象として確認します。
	 * <p>
	 * 本メソッドによる事前確認だけでは、同時登録による
	 * メールアドレスの重複を防止できません。
	 * 
	 * @param email 確認対象のメールアドレスです。
	 * @return 登録済みの場合はtrue、それ以外の場合はfalseを返します。
	 */
	public boolean emailExists(String email) {
		Integer count = jdbc.queryForObject(
				"SELECT COUNT(*) FROM app_users WHERE email = ?", Integer.class, email);
		return count != null && count > 0;
	}
	
	/**
	 * 新規利用者をACTIVEの状態で登録します。
	 * <p>
	 * パスワードのハッシュ化は本メソッドでは行いません。
	 * 呼び出し元でハッシュ化した値を指定する必要があります。
	 * 
	 * @param id 登録する利用者IDです。
	 * @param tenantId 所属するテナントIDです。
 	 * @param customerId 関連する顧客IDです。
 	 * @param email メールアドレスです。 
	 * @param displayName 表示名です。
	 * @param role 利用者の権限です。
	 * @param passwordHash ハッシュ化済みのパスワードです。
	 */
	public void insertUser(UUID id, UUID tenantId, UUID customerId, String email,
			String displayName, UserRole role, String passwordHash) {
		jdbc.update("""
				INSERT INTO app_users(id, tenant_id, customer_id, email, display_name,
					role, status, password_hash)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?)
				""", id, tenantId, customerId, email, displayName, 
			role.name(), UserStatus.ACTIVE.name(), passwordHash);
	}
	
	/**
	 * 指定されたテナントに所属する有効な管理者の人数を取得します。
	 * <p>
	 * 権限がADMINかつ状態がACTIVEである利用者を対象とします。
	 * <p>
	 * 本メソッドでは管理者の状態変更に対する排他制御を行いません。
	 * 最後の有効な管理者の無効化を防止する場合は、
	 * 状態変更処理と合わせて同時実行を考慮する必要があります。
	 * 
	 * @param tenantId 集計対象のテナントIDです。
	 * @return 有効な管理者の人数を返します。
	 */
	public int countActiveAdmins(UUID tenantId) {
		Integer count = jdbc.queryForObject("""
				SELECT COUNT(*) FROM app_users
				WHERE tenant_id = ? AND role = ? AND status = ?
				""", Integer.class, tenantId, UserRole.ADMIN.name(), UserStatus.ACTIVE.name());
		return count == null ? 0 : count;
	}
	
	/**
	 * 指定された利用者の状態を変更します。
	 * <p>
	 * 既存の認証状態を無効化するための識別情報として、
	 * セキュリティバージョンを加算します。
	 * 楽観的ロックによる更新が成立した場合のみ加算されます。
	 * <p>
	 * 本メソッドではセッションの直接的な破棄は行いません。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param userId 更新対象の利用者IDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 変更後の状態です。
	 * @return 更新に成功した場合は1、対象が存在しない場合
	 * 			またはバージョン番号が一致しない場合は0を返します。
	 */
	public int setUserStatus(UUID tenantId, UUID userId, long version, UserStatus status) {
		return jdbc.update("""
				UPDATE app_users SET status = ?, security_version = security_version + 1,
					updated_at = CURRENT_TIMESTAMP, version = version + 1
				WHERE tenant_id = ? AND id = ? AND version = ?
				""", status.name(), tenantId, userId, version);
	}
	
	/**
	 * 指定されたテナントに所属する顧客情報を取得します。
	 * 
	 * @param tenantId 取得対象のテナントIDです。
	 * @return 顧客情報の一覧を返します。
	 */
	public List<CustomerRow> findCustomersByTenantId(UUID tenantId) {
		return jdbc.query("""
				SELECT id, tenant_id, name, contact_email, contact_phone, status, version
				FROM customers WHERE tenant_id = ? ORDER BY name, id
				""", CUSTOMER, tenantId);
	}
	
	/**
	 * 指定されたテナントに所属する個別の顧客情報を取得します。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param customerId 取得対象の顧客IDです。
	 * @return 該当する顧客情報を返します。
	 * 			存在しない場合は空のOptionalを返します。
	 */
	public Optional<CustomerRow> findCustomerByTenantIdAndId(UUID tenantId, UUID customerId) {
		return findFirstRow(jdbc.query("""
				SELECT id, tenant_id, name, contact_email, contact_phone, status, version
				FROM customers WHERE tenant_id = ? AND id = ?
				""", CUSTOMER, tenantId, customerId));
	}
	
	/**
	 * 新規顧客を登録します。
	 * 
	 * @param id 登録する顧客IDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param name 顧客名です。
	 * @param email 連絡先メールアドレスです。
	 * @param phone 連絡先電話番号です。
	 */
	public void insertCustomer(UUID id, UUID tenantId, String name, String email, String phone) {
		jdbc.update("""
				INSERT INTO customers(id, tenant_id, name, contact_email, contact_phone)
				VALUES (?, ?, ?, ?, ?)
				""", id, tenantId, name, email, phone);
	}
	
	/**
	 * 指定された顧客の基本情報を更新します。
	 * 状態の変更は本メソッドでは行いません。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param id 更新対象の顧客IDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param name 変更後の顧客名です。
	 * @param email 変更後の連絡先メールアドレスです。
	 * @param phone 変更後の連絡先電話番号です。
	 * @return 更新に成功した場合は1、対象が存在しない場合
	 * 			またはバージョン番号が一致しない場合は0を返します。
	 */
	public int  updateCustomer(UUID tenantId, UUID id, long version,
			String name, String email, String phone) {
		return jdbc.update("""
				UPDATE customers SET name = ?, contact_email = ?, contact_phone = ?,
					updated_at = CURRENT_TIMESTAMP, version = version + 1
				WHERE tenant_id = ? AND id = ? AND version = ?
				""", name, email, phone, tenantId, id, version);
	}
	
	/**
	 * 指定された顧客の状態を更新します。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param id 更新対象の顧客IDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 変更後の状態です。
	 * @return 更新に成功した場合は1、対象が存在しない場合
	 * 			またはバージョン番号が一致しない場合は0を返します。
	 */
	public int setCustomerStatus(UUID tenantId, UUID id, long version, CustomerStatus status) {
		return jdbc.update("""
				UPDATE customers SET status = ?, updated_at = CURRENT_TIMESTAMP,
					version = version + 1
				WHERE tenant_id = ? AND id = ? AND version = ?
				""", status.name(), tenantId, id, version);
	}
	
	/**
	 * 指定されたテナントに所属するサービス情報を取得します。
	 * 
	 * @param tenantId 取得対象のテナントIDです。
	 * @return サービス情報の一覧を返します。
	 */
	public List<ServiceRow> findServicesByTenantId(UUID tenantId) {
		return jdbc.query("""
				SELECT id, tenant_id, name, status, version
				FROM services WHERE tenant_id = ? ORDER BY name, id
				""", SERVICE, tenantId);
	}
	
	/**
	 * 指定されたテナントに所属する個別のサービス情報を取得します。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param id 取得対象のサービスIDです。
	 * @return 該当するサービス情報を返します。
	 * 			存在しない場合は空のOptionalを返します。
	 */
	public Optional<ServiceRow> findServiceByTenantIdAndId(UUID tenantId, UUID id) {
		return findFirstRow(jdbc.query("""
				SELECT id, tenant_id, name, status, version
				FROM services WHERE tenant_id = ? AND id = ?
				""", SERVICE, tenantId, id));
	}
	
	/**
	 * 新規サービスを登録します。
	 * 
	 * @param id 登録するサービスIDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param name サービス名です。
	 */
	public void insertService(UUID id, UUID tenantId, String name) {
		jdbc.update("INSERT INTO services(id, tenant_id, name) VALUES (?, ?, ?)",
				id, tenantId, name);
	}
	
	/**
	 * 指定されたサービスの名称を変更します。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param id 更新対象のサービスIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param name 変更後のサービス名です。
	 * @return 更新に成功した場合は1、対象が存在しない場合
	 * 			またはバージョン番号が一致しない場合は0を返します。
	 */
	public int renameService(UUID tenantId, UUID id, long version, String name) {
		return jdbc.update("""
				UPDATE services SET name = ?, updated_at = CURRENT_TIMESTAMP,
					version = version + 1
				WHERE tenant_id = ? AND id = ? AND version = ?
				""", name, tenantId, id, version);
	}
	
	/**
	 * 指定されたサービスの状態を変更します。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param id 更新対象のサービスIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 変更後の状態です。
	 * @return 更新に成功した場合は1、対象が存在しない場合
	 * 		またはバージョン番号が一致しない場合は0を返します。
	 */
	public int setServiceStatus(UUID tenantId, UUID id, long version, ServiceStatus status) {
		return jdbc.update("""
				UPDATE services SET status = ?, updated_at = CURRENT_TIMESTAMP,
					version = version + 1
				WHERE tenant_id = ? AND id = ? AND version = ?
				""", status.name(), tenantId, id, version);
	}
	
	/**
	 * 指定されたテナントに所属する営業カレンダー情報を取得します。
	 * <p>
	 * 最新版を含むすべての改訂版を取得します。
	 * 
	 * @param tenantId 取得対象のテナントIDです。
	 * @return 営業カレンダー情報の一覧を返します。
	 */
	public List<CalendarRow> findCalendarVersionsByTenantId(UUID tenantId) {
		return jdbc.query("""
				SELECT id, tenant_id, name, revision FROM calendar_versions
				WHERE tenant_id = ? ORDER BY name, revision DESC 
				""", CALENDAR, tenantId);
	}
	
	/**
	 * 指定された営業カレンダーのバージョン情報を取得します。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param id 取得対象の営業カレンダーのバージョンIDです。
	 * @return 該当する営業カレンダー情報を返します。
	 * 			存在しない場合は空のOptionalを返します。
	 */
	public Optional<CalendarRow> findCalendarVersionByTenantIdAndId(UUID tenantId, UUID id) {
		return findFirstRow(jdbc.query("""
				SELECT id, tenant_id, name, revision FROM calendar_versions
				WHERE tenant_id = ? AND id = ?
				""", CALENDAR, tenantId, id));
	}
	
	/**
	 * 指定された営業カレンダーの次回改定番号を取得します。
	 * <p>
	 * 同一テナント内の同じ名称の営業カレンダーを対象として、
	 * 現在の最大改定番号に1を加算します。
	 * <p>
	 * 本メソッドでは改定番号の確保や排他制御を行いません。
	 * 同時実行による改定番号の重複を防止するため、
	 * 呼び出し元の処理及びDBの制約を考慮する必要があります。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param name 営業カレンダー名です。
	 * @return 次回の改定番号を返します。
	 * 			同名の営業カレンダーが存在しない場合は1を返します。
	 */
	public int findNextCalendarRevision(UUID tenantId, String name) {
		Integer revision = jdbc.queryForObject("""
				SELECT COALESCE(MAX(revision), 0) + 1 FROM calendar_versions
				WHERE tenant_id = ? AND name = ?
				""", Integer.class, tenantId, name);
		return revision == null ? 1 : revision;
	}
	
	/**
	 * 営業カレンダーのバージョン情報及び営業時間を登録します。
	 * <p>
	 * 既存の営業カレンダーは更新せず、新規バージョンとして登録します。
	 * タイムゾーンはAsia/Tokyoとし、月曜日から金曜日まで
	 * 共通の営業時間を設定します。
	 * <p>
	 * 営業カレンダーと営業時間の整合性を維持するため、
	 * 呼び出し元で一連の登録処理を同一トランザクション内で
	 * 実行する必要があります。
	 * 
	 * @param id 登録する営業カレンダーのバージョンIDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param name 営業カレンダー名です。
	 * @param revision 登録する改定番号です。
	 * @param creatorId 登録を行った利用者IDです。
	 * @param opensAt 営業開始時刻です。
	 * @param closesAt 営業終了時刻です。
	 */
	public void insertCalendar(UUID id, UUID tenantId, String name, int revision,
				UUID creatorId, LocalTime opensAt, LocalTime closesAt) {
		jdbc.update("""
				INSERT INTO calendar_versions(id, tenant_id, name, revision, zone_id, created_by)
				VALUES (?, ?, ?, ?, 'Asia/Tokyo', ?)
				""", id, tenantId, name, revision, creatorId);
		for (int weekday = 1; weekday <= 5; weekday++) {
			jdbc.update("""
					INSERT INTO business_hours(id, tenant_id, calendar_version_id,
						weekday, opens_at, closes_at) VALUES (?, ?, ?, ?, ?, ?)
					""", UUID.randomUUID(), tenantId, id, weekday, opensAt, closesAt);
		}
	}
	
	/**
	 * 指定されたテナントに所属する契約情報を取得します。
	 * 過去の契約バージョンは含めず、現在の契約バージョンを取得します。
	 * 
	 * @param tenantId 取得対象のテナントIDです。
	 * @return 契約情報の一覧を返します。
	 */
	public List<ContractRow> findContractsByTenantId(UUID tenantId) {
		return jdbc.query(CONTRACT_SELECT + "WHERE c.tenant_id = ? ORDER BY c.created_at DESC, c.id",
				CONTRACT, tenantId);
	}
	
	/**
	 * 指定された契約情報を現在の契約バージョンと合わせて取得します。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param id 取得対象の契約IDです。
	 * @return 該当する契約情報を返します。
	 * 			取得結果が存在しない場合は空のOptionalを返します。
	 */
	public Optional<ContractRow> findContractByTenantIdAndId(UUID tenantId, UUID id) {
		return findFirstRow(jdbc.query(CONTRACT_SELECT + "WHERE c.tenant_id = ? AND c.id = ?",
				CONTRACT, tenantId, id));
	}
	
	/**
	 * 新規契約及び初回の契約バージョンを登録します。
	 * <p>
	 * 契約の状態はACTIVEとし、改定番号1の契約バージョンを
	 * 現在適用されるバージョンとして登録します。
	 * <p>
	 * 契約本体を先に登録するため、現在の契約バージョンへの
	 * 外部キー制約が登録完了まで遅延評価されることを前提とします。
	 * 契約本体と契約バージョンの整合性を維持するため、
	 * 呼び出し元で同一トランザクション内にて実行する必要があります。
	 * 
	 * @param id 登録する契約IDです。
	 * @param versionId 初回の契約バージョンIDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param customerId 契約先の顧客IDです。
	 * @param serviceId 契約対象のサービスIDです。
	 * @param startsOn 契約開始日です。
	 * @param endsOn 契約終了日です。
	 * @param minutes 契約で定められた目標時間(分)です。
	 * @param calendarId 適用する営業カレンダーのバージョンIDです。
	 * @param creatorId 登録を行った利用者IDです。
	 */
	public void insertContract(UUID id, UUID versionId, UUID tenantId, UUID customerId,
			UUID serviceId, LocalDate startsOn, LocalDate endsOn, int minutes,
			UUID calendarId, UUID creatorId) {
		jdbc.update("""
				INSERT INTO contracts(id, tenant_id, customer_id, service_id, starts_on,
					ends_on, status, current_version_id)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?)
				""", id, tenantId, customerId, serviceId, startsOn, endsOn,
				ContractStatus.ACTIVE.name(), versionId);
		insertContractVersion(versionId, tenantId, id, 1, startsOn, endsOn,
				minutes, calendarId, creatorId);
	}
	
	/**
	 * 指定された契約の新規バージョンを登録します。
	 * <p>
	 * 契約内容の改訂履歴を保持するため、既存の契約バージョンは
	 * 更新せず、新規レコードとして登録します。
	 * <p>
	 * 本メソッドでは契約本体の現在のバージョンを変更しません。
	 * 契約改定時は、契約本体の更新処理と同一トランザクション内で
	 * 実行する必要があります。
	 * 
	 * @param versionId 登録する契約バージョンIDです。
	 * @param tenantId 所属するテナントIDです。
	 * @param contractId 対象の契約IDです。
	 * @param revision 登録する改定番号です。
	 * @param startsOn 契約開始日です。
	 * @param endsOn 契約終了日です。
	 * @param minutes 契約で定められた目標時間(分)
	 * @param calendarId 適用する営業カレンダーのバージョンIDです。
	 * @param creatorId 登録を行った利用者IDです。
	 */
	public void insertContractVersion(UUID versionId, UUID tenantId, UUID contractId,
			int revision, LocalDate startsOn, LocalDate endsOn, int minutes,
			UUID calendarId, UUID creatorId) {
		jdbc.update("""
				INSERT INTO contract_versions(id, tenant_id, contract_id, revision,
					starts_on, ends_on, target_minutes, calendar_version_id, created_by)
				VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", versionId, tenantId, contractId, revision, startsOn, endsOn,
				minutes, calendarId, creatorId);
	}
	
	/**
	 * 指定された契約に適用する契約バージョン及び契約期間を更新します。
	 * <p>
	 * 新規契約バージョンの登録は本メソッドでは行いません。
	 * 契約本体と契約バージョンの整合性を維持するため、
	 * 呼び出し元で同一トランザクション内にて処理する必要があります。
	 * <p>
	 * 新規契約バージョンの登録後に更新件数が0となった場合は、
	 * 登録済みの契約バージョンが意図せず残らないよう、
	 * 一連の処理をロールバックする必要があります。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param id 更新対象の契約IDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param versionId 適用する契約バージョンIDです。
	 * @param startsOn 変更後の契約開始日です。
	 * @param endsOn 変更後の契約終了日です。
	 * @return 更新に成功した場合は1、対象が存在しない場合
	 * 			またはバージョン番号が一致しない場合は0を返します。
	 */
	public int reviseContract(UUID tenantId, UUID id, long version, UUID versionId,
			LocalDate startsOn, LocalDate endsOn) {
		return jdbc.update("""
				UPDATE contracts SET current_version_id = ?, starts_on = ?, ends_on = ?,
					updated_at = CURRENT_TIMESTAMP, version = version + 1
				WHERE tenant_id = ? AND id = ? AND version = ?
				""", versionId, startsOn, endsOn, tenantId, id, version);
	}
	
	/**
	 * 指定された契約の状態を変更します。
	 * 契約バージョンの追加や契約内容の変更は行いません。
	 * 
	 * @param tenantId 所属するテナントIDです。
	 * @param id 更新対象の契約IDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 変更後の状態です。
	 * @return 更新に成功した場合は1、対象が存在しない場合
	 * 			またはバージョン番号が一致しない場合は0を返します。
	 */
	public int setContractStatus(UUID tenantId, UUID id, long version, ContractStatus status) {
		return jdbc.update("""
				UPDATE contracts SET status = ?, updated_at = CURRENT_TIMESTAMP,
					version = version + 1
				WHERE tenant_id = ? AND id = ? AND version = ?
				""", status.name(), tenantId, id, version);
	}
}
