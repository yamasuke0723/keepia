package jp.keepia.management;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import jp.keepia.domain.ContractStatus;
import jp.keepia.domain.CustomerStatus;
import jp.keepia.domain.ServiceStatus;
import jp.keepia.domain.TenantStatus;
import jp.keepia.domain.UserRole;
import jp.keepia.domain.UserStatus;
import jp.keepia.management.ManagementStore.CalendarRow;
import jp.keepia.management.ManagementStore.ContractRow;
import jp.keepia.management.ManagementStore.CustomerRow;
import jp.keepia.management.ManagementStore.ServiceRow;
import jp.keepia.management.ManagementStore.TenantRow;
import jp.keepia.management.ManagementStore.UserRow;
import jp.keepia.security.AccessPolicy;
import jp.keepia.security.AccessScope;
import jp.keepia.security.EmailNormalizer;

/**
 * テナント、利用者、顧客、サービス、営業時間カレンダーおよび契約の管理操作を提供します。
 * <p>
 * 操作者の権限と操作対象のテナントを照合し、その操作が許可されているかを判定します。
 * 入力値の形式に加え、最後の有効な管理者を停止できないなどの業務ルールも検証します。
 * <p>
 * データの取得・更新は {@link ManagementStore} に移譲し、一連の書き込みを
 * トランザクションとして管理します。例えば、契約の改定では新しい版の登録と
 * 契約本体の現在版の切り替えをまとめて行い、切り替えが競合した場合は登録も取り消します。
 */
@Service
public class ManagementService {
	
	/** 管理画面で扱う名称と利用者の表示名に共通の最大文字数です。 */
	private static final int NAME_MAX_LENGTH = 100;
	
	/** 管理情報を読み書きするデータアクセス部品です。 */
	private final ManagementStore store;
	
	/** 操作者の権限と所属範囲を検証する認可ポリシーです。 */
	private final AccessPolicy accessPolicy;
	
	/** 初期パスワードをハッシュ化するエンコーダーです。 */
	private final PasswordEncoder passwordEncoder;
	
	/**
	 * 必要なRepository、認可部品、パスワードエンコーダーを受け取ります。
	 * 
	 * @param store 管理情報を読み書きするデータアクセス部品です。
	 * @param accessPolicy 操作者の権限と所属範囲を検証する認可ポリシーです。
	 * @param passwordEncoder 初期パスワードをハッシュ化するエンコーダーです。
	 */
	public ManagementService(ManagementStore store, AccessPolicy accessPolicy, 
			PasswordEncoder passwordEncoder) {
		this.store = store;
		this.accessPolicy = accessPolicy;
		this.passwordEncoder = passwordEncoder;
	}
	
	/**
	 * 管理画面へのアクセス権を確認します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	public void requireManager(AccessScope scope) {
		accessPolicy.requireRole(scope, UserRole.OPERATOR, UserRole.ADMIN);
	}
	
	/**
	 * OPERATOR向けの保守会社一覧を取得します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @return 全テナントの一覧を返します。該当する行がなければ空の一覧を返します。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	public List<TenantRow> listAllTenants(AccessScope scope) {
		requireOperator(scope);
		return store.findAllTenants();
	}
	
	/**
	 * 保守会社を追加します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param name テナントの名称です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	@Transactional
	public void createTenant(AccessScope scope, String name) {
		requireOperator(scope);
		store.insertTenant(UUID.randomUUID(), normalizeRequiredText(name, "会社名", NAME_MAX_LENGTH));
	}
	
	/**
	 * 保守会社名を変更します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param name テナントの名称です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	@Transactional
	public void renameTenant(AccessScope scope, UUID tenantId, long version, String name) {
		requireOperator(scope);
		requireFound(store.findTenantById(tenantId).orElse(null));
		requireSingleRowUpdated(store.renameTenant(tenantId, version, normalizeRequiredText(name, "会社名", NAME_MAX_LENGTH)));
	}
	
	/**
	 * 運営者の権限を確認し、指定された保守会社の利用状態を変更します。
	 * <p>
	 * 更新時にバージョン番号を照合し、更新件数が1件でなければ競合として扱います。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 状態を変更する保守会社のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 画面から受け取った変更先の状態です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 変更先がACTIVEとSTOPPEDのいずれにも一致しない場合です。
	 * @throws ResponseStatusException 保守会社が見つからない場合は404、
	 * 			更新件数が1件でない場合は409を返します。
	 */
	@Transactional
	public void setTenantStatus(AccessScope scope, UUID tenantId, long version, String status) {
		requireOperator(scope);
		requireFound(store.findTenantById(tenantId).orElse(null));
		TenantStatus next = parseTenantStatusForUpdate(status);
		requireSingleRowUpdated(store.setTenantStatus(tenantId, version, next));
	}
	
	/**
	 * 指定会社の利用者を取得します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @return 指定テナントの利用者の一覧を返します。該当する行が無ければ空の一覧を返します。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	public List<UserRow> listUsersForTenant(AccessScope scope, UUID tenantId) {
		requireManagerForTenant(scope, tenantId);
		return store.findUsersByTenantId(tenantId);
	}
	
	/**
	 * 保守会社へ利用者を追加します。
	 * <p>
	 * OPERATORはADMINだけ、ADMINはSTAFFまたはCUSTOMERだけを追加できます。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param customerId 関連する顧客のIDです。
	 * @param email 利用者のログインメールアドレスです。
	 * @param displayName 利用者の表示名です。
	 * @param role 新規利用者に割り当てる権限です。
	 * @param rawPassword ハッシュ化前の初期パスワードです。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 権限の割り当て、顧客の指定、
	 * 			メールアドレス、初期パスワードなどが登録条件を満たさない場合です。
	 */
	@Transactional
	public void createUser(AccessScope scope, UUID tenantId, UUID customerId,
			String email, String displayName, UserRole role, String rawPassword) {
		requireManagerForTenant(scope, tenantId);
		if(scope.role() == UserRole.OPERATOR && role != UserRole.ADMIN
				|| scope.role() == UserRole.ADMIN
					&& role != UserRole.STAFF && role != UserRole.CUSTOMER) {
			throw new IllegalArgumentException("追加できない権限です。");
		}
		if(role == UserRole.CUSTOMER) {
			if(customerId == null || !isActiveCustomer(tenantId, customerId)) {
				throw new IllegalArgumentException("有効な顧客を選んでください。");
			}
		} else if(customerId != null) {
			throw new IllegalArgumentException("この権限に顧客IDは設定できません。");
		}
		requireActiveTenant(tenantId);
		String normalizedEmail = EmailNormalizer.normalize(email);
		if(normalizedEmail.length() > 254
				|| !normalizedEmail.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
			throw new IllegalArgumentException("メールアドレスを確認してください。");
		}
		if(store.emailExists(normalizedEmail)) {
			throw new IllegalArgumentException("このメールアドレスは登録済みです。");
		}
		if(rawPassword == null || rawPassword.length() < 12 || rawPassword.length() > 128) {
			throw new IllegalArgumentException("初期パスワードは12～128文字にしてください。");
		}
		String hash = passwordEncoder.encode(rawPassword);
		store.insertUser(UUID.randomUUID(), tenantId, customerId, normalizedEmail,
				normalizeRequiredText(displayName, "表示名", NAME_MAX_LENGTH), role, hash);
	}
	
	/**
	 * 利用者を停止または再開し、過去のセッションを失効させます。
	 * 
	 * @param scope 操作対象の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param userId 対象利用者のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param nextStatus 変更後の状態です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 自分自身または最後の有効な管理者の停止など、
	 * 			許可されていない変更を要求した場合です。
	 */
	@Transactional
	public void setUserStatus(AccessScope scope, UUID tenantId, UUID userId,
			long version, String nextStatus) {
		requireManagerForTenant(scope, tenantId);
		UserRow user = requireFound(store.findUserByTenantIdAndId(tenantId, userId).orElse(null));
		if(scope.userId().equals(userId)) {
			throw new IllegalArgumentException("自分自身の状態は変更できません。");
		}
		if(scope.role() == UserRole.ADMIN && !UserRole.STAFF.equals(user.role())
				&& !UserRole.CUSTOMER.equals(user.role())) {
			throw new IllegalArgumentException("この利用者の状態は変更できません。");
		}
		UserStatus next = parseUserStatusForUpdate(nextStatus);
		if(next == UserStatus.ACTIVE && user.status() == UserStatus.INVITED) {
			throw new IllegalArgumentException("招待中の利用者はこの画面から有効化できません。");
		}
		if(next == UserStatus.STOPPED && user.role() == UserRole.ADMIN
				&& user.status() == UserStatus.ACTIVE && store.countActiveAdmins(tenantId) <= 1) {
			throw new IllegalArgumentException("最後の有効な管理者は停止できません。");
		}
		requireSingleRowUpdated(store.setUserStatus(tenantId, userId, version, next));
	}
	
	/**
	 * 自社顧客の一覧を取得します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @return 指定テナントの顧客の一覧を返します。該当する行がなければ空の一覧を返します。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	public List<CustomerRow> listCustomersForTenant(AccessScope scope, UUID tenantId) {
		requireAdminForTenant(scope, tenantId);
		return store.findCustomersByTenantId(tenantId);
	}
	
	/**
	 * 自社顧客を追加します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param name 顧客の名称です。
	 * @param email 顧客の連絡先メールアドレスです。
	 * @param phone 顧客の連絡先電話番号です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 保守会社が停止中か、顧客名や連絡先が登録条件を満たさない場合です。
	 * @throws ResponseStatusException 保守会社が見つからない場合は404を返します。
	 */
	@Transactional
	public void createCustomer(AccessScope scope, UUID tenantId,
			String name, String email, String phone) {
		requireAdminForTenant(scope, tenantId);
		requireActiveTenant(tenantId);
		store.insertCustomer(UUID.randomUUID(), tenantId, normalizeRequiredText(name, "顧客名", NAME_MAX_LENGTH),
				normalizeContactEmail(email), normalizePhoneNumber(phone));
	}
	
	/**
	 * 自社顧客の名称と連絡先を変更します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
 	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象顧客のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param name 顧客の名称です。
	 * @param email 顧客の連絡先メールアドレスです。
	 * @param phone 顧客の連絡先電話番号です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 顧客名や連絡先が登録条件を満たさない場合です。
	 * @throws ResponseStatusException 対象が見つからない場合は404、更新件数が1件でない場合は409を返します。
	 */
	@Transactional
	public void updateCustomer(AccessScope scope, UUID tenantId, UUID id, long version,
			String name, String email, String phone) {
		requireAdminForTenant(scope, tenantId);
		requireFound(store.findCustomerByTenantIdAndId(tenantId, id).orElse(null));
		requireSingleRowUpdated(store.updateCustomer(tenantId, id, version, 
				normalizeRequiredText(name, "顧客名", NAME_MAX_LENGTH), normalizeContactEmail(email),
				normalizePhoneNumber(phone)));
	}
	
	/**
	 * 自社顧客を停止または再開します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象顧客のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param nextStatus 変更後の状態です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 変更先がACTIVEとSTOPPEDのいずれにも一致しない場合です。
	 * @throws ResponseStatusException 対象が見つからない場合は404、更新件数が1件でない場合は409を返します。
	 */
	@Transactional
	public void setCustomerStatus(AccessScope scope, UUID tenantId, UUID id,
			long version, String nextStatus) {
		requireAdminForTenant(scope, tenantId);
		requireFound(store.findCustomerByTenantIdAndId(tenantId, id).orElse(null));
		CustomerStatus next = parseCustomerStatusForUpdate(nextStatus);
		requireSingleRowUpdated(store.setCustomerStatus(tenantId, id, version, next));
	}
	
	/**
	 * 自社サービスの一覧を取得します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @return 指定テナントのサービス一覧を返します。該当する行が無ければ空の一覧を返します。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	public List<ServiceRow> listServicesForTenant(AccessScope scope, UUID tenantId) {
		requireAdminForTenant(scope, tenantId);
		return store.findServicesByTenantId(tenantId);
	}
	
	/**
	 * 契約対象サービスを追加します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param name サービスの名称です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 保守会社が停止中か、サービス名が登録条件を満たさない場合です。
	 * @throws ResponseStatusException 保守会社が見つからない場合は404を返します。
	 */
	@Transactional
	public void createService(AccessScope scope, UUID tenantId, String name) {
		requireAdminForTenant(scope, tenantId);
		requireActiveTenant(tenantId);
		store.insertService(UUID.randomUUID(), tenantId, normalizeRequiredText(name, "サービス名", NAME_MAX_LENGTH));
	}
	
	/**
	 * 契約対象サービスの名称を変更します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象サービスのIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param name サービスの名称です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException サービス名が空か、{@value #NAME_MAX_LENGTH}文字を超える場合です。
	 * @throws ResponseStatusException 対象が見つからない場合は404、更新件数が1件でない場合は409を返します。
	 */
	@Transactional
	public void renameService(AccessScope scope, UUID tenantId, UUID id,
			long version, String name) {
		requireAdminForTenant(scope, tenantId);
		requireFound(store.findServiceByTenantIdAndId(tenantId, id).orElse(null));
		requireSingleRowUpdated(store.renameService(tenantId, id, version, 
				normalizeRequiredText(name, "サービス名", NAME_MAX_LENGTH)));
	}
	
	/**
	 * 契約対象サービスを停止または再開します。
	 * 
	 * @param scope 操作対象の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象サービスのIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param nextStatus 変更後の状態です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 変更先がACTIVEとSTOPPEDのいずれにも一致しない場合です。
	 * @throws ResponseStatusException 対象が見つからない場合は404、更新件数が1件でない場合は409を返します。
	 */
	@Transactional
	public void setServiceStatus(AccessScope scope, UUID tenantId, UUID id,
			long version, String nextStatus) {
		requireAdminForTenant(scope, tenantId);
		requireFound(store.findServiceByTenantIdAndId(tenantId, id).orElse(null));
		ServiceStatus next = parseServiceStatusForUpdate(nextStatus);
		requireSingleRowUpdated(store.setServiceStatus(tenantId, id, version, next));
	}
	
	/**
	 * 自社の営業カレンダーの版を取得します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @return 指定テナントのカレンダーの版の一覧を返します。該当する行がなければ空の一覧を返します。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	public List<CalendarRow> listCalendarVersionsForTenant(AccessScope scope, UUID tenantId) {
		requireAdminForTenant(scope, tenantId);
		return store.findCalendarVersionsByTenantId(tenantId);
	}
	
	/**
	 * 月曜から金曜の営業時間を新しい不変版として登録します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param name カレンダーの名称です。
	 * @param opensAt 営業開始時刻です。
	 * @param closesAt 営業終了時刻です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 保守会社が停止中か、
	 * 			営業時間またはカレンダー名が登録条件を満たさない場合です。
	 * @throws ResponseStatusException 保守会社が見つからない場合は404を返します。
	 */
	@Transactional
	public void createCalendar(AccessScope scope, UUID tenantId, String name,
			LocalTime opensAt, LocalTime closesAt) {
		requireAdminForTenant(scope, tenantId);
		requireActiveTenant(tenantId);
		if(opensAt == null || closesAt == null || !opensAt.isBefore(closesAt)) {
			throw new IllegalArgumentException("営業時間の開始と終了を確認してください。");
		}
		String calendarName = normalizeRequiredText(name, "カレンダー名", NAME_MAX_LENGTH);
		int version = store.findNextCalendarRevision(tenantId, calendarName);
		store.insertCalendar(UUID.randomUUID(), tenantId, calendarName, version,
				scope.userId(), opensAt, closesAt);
	}
	
	/**
	 * 自社契約の一覧を取得します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
 	 * @param tenantId 操作対象のテナントIDです。
 	 * @return 指定テナントの契約の一覧を返します。該当する行がなければ空の一覧を返します。
 	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	public List<ContractRow> listContractsForTenant(AccessScope scope, UUID tenantId) {
		requireAdminForTenant(scope, tenantId);
		return store.findContractsByTenantId(tenantId);
	}
	
	/**
	 * 契約とその初版を同時に登録します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param customerId 関連する顧客IDです。
	 * @param serviceId 契約対象サービスのIDです。
	 * @param calendarId 適用する営業時間カレンダーの版IDです。
	 * @param startsOn 契約開始日です。
	 * @param endsOn 契約終了日(無期限の場合はnull)です。
	 * @param targetMinutes 契約で定めた目標時間(分)です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 保守会社が停止中か、
	 * 			参照先・契約期間・目標時間が登録条件を満たさない場合です。
	 * @throws ResponseStatusException 保守会社が見つからない場合は404を返します。
	 */
	@Transactional
	public void createContract(AccessScope scope, UUID tenantId, UUID customerId,
			UUID serviceId, UUID calendarId, LocalDate startsOn, LocalDate endsOn,
			int targetMinutes) {
		requireAdminForTenant(scope, tenantId);
		requireActiveTenant(tenantId);
		validateContractInput(tenantId, customerId, serviceId, calendarId,
				startsOn, endsOn, targetMinutes);
		store.insertContract(UUID.randomUUID(), UUID.randomUUID(), tenantId, 
				customerId, serviceId, startsOn, endsOn, targetMinutes,
				calendarId, scope.userId());
	}
	
	/**
	 * 契約の改訂版を追加し、現在版を切り替えます。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象契約のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param calendarId 適用する営業時間カレンダーの版IDです。
	 * @param startsOn 契約開始日です。
	 * @param endsOn 契約終了日(無期限の場合はnull)です。
	 * @param targetMinutes 契約で定めた目標時間(分)です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 参照先・契約期間・目標時間が改定条件を満たさない場合です。
	 * @throws ResponseStatusException 対象が見つからないか、契約がすでに更新されている場合です。
	 */
	@Transactional
	public void reviseContract(AccessScope scope, UUID tenantId, UUID id, long version,
			UUID calendarId, LocalDate startsOn, LocalDate endsOn, int targetMinutes) {
		requireAdminForTenant(scope, tenantId);
		ContractRow old = requireFound(store.findContractByTenantIdAndId(tenantId, id).orElse(null));
		if(old.version() != version) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "更新済みの契約です。");
		}
		validateContractInput(tenantId, old.customerId(), old.serviceId(), calendarId,
				startsOn, endsOn, targetMinutes);
		UUID revisionId = UUID.randomUUID();
		store.insertContractVersion(revisionId, tenantId, id, old.revision() + 1,
				startsOn, endsOn, targetMinutes, calendarId, scope.userId());
		requireSingleRowUpdated(store.reviseContract(tenantId, id, version, revisionId, startsOn, endsOn));
	}
	
	/**
	 * 契約を停止または再開します。
	 * <p>
	 * 有効化する場合は、現在の契約に指定された顧客・サービスの有効性、
	 * カレンダーの版、契約期間、目標時間を再検証します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象契約のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param nextStatus 変更後の状態です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 * @throws IllegalArgumentException 変更先が不正な場合、
	 * 			または有効化する契約が再検証の条件を満たさない場合です。
	 * @throws ResponseStatusException 対象が見つからない場合は404、更新件数が1件でない場合は409を返します。
	 */
	@Transactional
	public void setContractStatus(AccessScope scope, UUID tenantId, UUID id,
			long version, String nextStatus) {
		requireAdminForTenant(scope, tenantId);
		ContractRow current = requireFound(store.findContractByTenantIdAndId(tenantId, id).orElse(null));
		ContractStatus next = parseContractStatusForUpdate(nextStatus);
		if(next == ContractStatus.ACTIVE) {
			validateContractInput(tenantId, current.customerId(), current.serviceId(),
					current.calendarVersionId(), current.startsOn(), current.endsOn(),
					current.targetMinutes());
		}
		requireSingleRowUpdated(store.setContractStatus(tenantId, id, version, next));
	}
	
	/**
	 * 契約に指定された自社の参照先と期間の妥当性を確認します。
	 * 
	 * @param tenantId 操作対象のテナントIDです。
	 * @param customerId 関連する顧客のIDです。
	 * @param serviceId 契約対象のサービスIDです。
	 * @param calendarId 適用する営業時間カレンダーの版IDです。
	 * @param startsOn 契約開始日です。
	 * @param endsOn 契約終了日(無期限の場合はnull)です。
	 * @param targetMinutes 契約で定めた目標時間(分)です。
	 * @throws IllegalArgumentException 参照先が無効、契約期間が逆順、または目標時間が正でない場合です。
	 */
	private void validateContractInput(UUID tenantId, UUID customerId, UUID serviceId, UUID calendarId,
			LocalDate startsOn, LocalDate endsOn, int targetMinutes) {
		if(customerId == null || !isActiveCustomer(tenantId, customerId)
				|| serviceId == null || !store.findServiceByTenantIdAndId(tenantId, serviceId)
					.filter(row -> row.status() == ServiceStatus.ACTIVE).isPresent()
				|| calendarId == null || store.findCalendarVersionByTenantIdAndId(tenantId, calendarId).isEmpty()) {
			throw new IllegalArgumentException("有効な自社顧客・サービス・カレンダーを選んでください。");
		}
		if(startsOn == null || endsOn != null && endsOn.isBefore(startsOn)
				|| targetMinutes <= 0) {
			throw new IllegalArgumentException("契約期間と目標時間を確認してください。");
		}
	}
	
	/**
	 * 顧客が自社所属かつ有効かを確認します。
	 * 
	 * @param tenantId 操作対象のテナントIDです。
	 * @param customerId 関連する顧客IDです。
	 * @return 指定のテナントに所属し、有効な顧客が見つかった場合にtrueを返します。
	 */
	private boolean isActiveCustomer(UUID tenantId, UUID customerId) {
		return store.findCustomerByTenantIdAndId(tenantId, customerId)
				.filter(row -> row.status() == CustomerStatus.ACTIVE).isPresent();
	}
	
	/**
	 * 新規データを受け入れられる会社か確認します。
	 * 
	 * @param tenantId 操作対象のテナントIDです。
	 * @throws IllegalArgumentException テナントが停止している場合です。
	 * @throws ResponseStatusException 指定したテナントが存在しない場合です。
	 */
	private void requireActiveTenant(UUID tenantId) {
		TenantRow tenant = requireFound(store.findTenantById(tenantId).orElse(null));
		if(tenant.status() != TenantStatus.ACTIVE) {
			throw new IllegalArgumentException("停止中の保守会社には追加できません。");
		}
	}
	
	/**
	 * 運営者権限を要求します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	private void requireOperator(AccessScope scope) {
		accessPolicy.requireRole(scope, UserRole.OPERATOR);
	}
	
	/**
	 * 運営者または対象会社の管理者に限定します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	private void requireManagerForTenant(AccessScope scope, UUID tenantId) {
		requireManager(scope);
		accessPolicy.requireTenant(scope, tenantId);
	}
	
	/**
	 * 対象会社の管理者に限定します。
	 * 
	 * @param scope 操作者の権限と所属範囲です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @throws org.springframework.security.access.AccessDeniedException
	 * 			操作者にこの操作に必要な権限または所属範囲がない場合です。
	 */
	private void requireAdminForTenant(AccessScope scope, UUID tenantId) {
		accessPolicy.requireRole(scope, UserRole.ADMIN);
		accessPolicy.requireTenant(scope, tenantId);
	}
	
	/**
	 * 必須名称の前後空白と長さを確認します。
	 * 
	 * @param value 検証対象の値です。
	 * @param label 入力項目の表示名です。
	 * @param maxLength 許容する最大文字数です。
	 * @return 前後の空白を除いた必須入力値を返します。
	 * @throws IllegalArgumentException 入力が空または最大文字数を超えている場合です。
	 */
	private static String normalizeRequiredText(String value, String label, int maxLength) {
		String normalized = value == null ? "" : value.strip();
		if(normalized.isEmpty() || normalized.length() > maxLength) {
			throw new IllegalArgumentException(label + "は1～" + maxLength + "文字にしてください。");
		}
		return normalized;
	}
	
	/**
	 * 顧客の連絡先メールアドレスを正規化します。
	 * 
	 * @param value 検証対象の値です。
	 * @return 正規化と検証を終えた連絡先メールアドレスを返します。
	 * @throws IllegalArgumentException 正規化後のメールアドレスの長さまたは書式が無効な場合です。
	 */ 
	private static String normalizeContactEmail(String value) {
		String email = EmailNormalizer.normalize(value);
		if(email.length() > 254 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
			throw new IllegalArgumentException("連絡先メールアドレスを確認してください。");
		}
		return email;
	}
	
	/**
	 * 空欄の電話番号をNULLとして扱います。
	 * 
	 * @param value 検証対象の値です。
	 * @return 前後の空白を除いた電話番号を返します。入力が空の場合はnullを返します。
	 * @throws IllegalArgumentException 電話番号が30文字を超える場合です。
	 */
	private static String normalizePhoneNumber(String value) {
		String phone = value == null ? "" : value.strip();
		if(phone.length() > 30) {
			throw new IllegalArgumentException("電話番号は30文字以内にしてください。");
		}
		return phone.isEmpty() ? null : phone;
	}

	/**
	 * 保守会社の状態変更で指定できる値を、テナントの状態に変換します。
	 * 
	 * @param value 画面から受け取った変更先の状態です。
	 * @return 変更先として指定できるテナントの状態を返します。
	 * @throws IllegalArgumentException 値がACTIVEとSTOPPEDのいずれにも一致しない場合です。 
 	 */
	private static TenantStatus parseTenantStatusForUpdate(String value) {
		if(TenantStatus.ACTIVE.name().equals(value)) {
			return TenantStatus.ACTIVE;
		}
		if(TenantStatus.STOPPED.name().equals(value)) {
			return TenantStatus.STOPPED;
		}
		throw new IllegalArgumentException("不正な状態です。");
	}
	
	/**
	 * 利用者の状態変更で指定できる値を、利用者の状態に変換します。
	 * <p>
	 * 招待中を表す{@code INVITED} は変更先として受け付けません。
	 * 
	 * @param value 画面から受け取った変更先の状態です。
	 * @return 変更先として指定できる利用者の状態を返します。
	 * @throws IllegalArgumentException 値がACTIVEとSTOPPEDのいずれにも一致しない場合です。
	 */
	private static UserStatus parseUserStatusForUpdate(String value) {
		if(UserStatus.ACTIVE.name().equals(value)) {
			return UserStatus.ACTIVE;
		}
		if(UserStatus.STOPPED.name().equals(value)) {
			return UserStatus.STOPPED;
		}
		throw new IllegalArgumentException("不正な状態です。");
	}
	
	/**
	 * 顧客の状態変更で指定できる値を、顧客の状態に変換します。
	 * 
	 * @param value 画面から受け取った変更先の状態です。
	 * @return 変更先として指定できる顧客の状態を返します。
	 * @throws IllegalArgumentException 値がACTIVEとSTOPPEDのいずれにも一致しない場合です。
	 */
	private static CustomerStatus parseCustomerStatusForUpdate(String value) {
		if(CustomerStatus.ACTIVE.name().equals(value)) {
			return CustomerStatus.ACTIVE;
		}
		if(CustomerStatus.STOPPED.name().equals(value)) {
			return CustomerStatus.STOPPED;
		}
		throw new IllegalArgumentException("不正な状態です。");
	}
	
	/**
	 * サービスの状態変更で指定できる値を、サービスの状態に変換します。
	 * 
	 * @param value 画面から受け取った変更先の状態です。
	 * @return 変更先として指定できるサービスの状態を返します。
	 * @throws IllegalArgumentException 値がACTIVEとSTOPPEDのいずれにも一致しない場合です。
	 */
	private static ServiceStatus parseServiceStatusForUpdate(String value) {
		if(ServiceStatus.ACTIVE.name().equals(value)) {
			return ServiceStatus.ACTIVE;
		}
		if(ServiceStatus.STOPPED.name().equals(value)) {
			return ServiceStatus.STOPPED;
		}
		throw new IllegalArgumentException("不正な状態です。");
	}
	
	/**
	 * 契約の状態変更で指定できる値を、契約の状態に変換します。
	 * 
	 * @param value 画面から受け取った変更先の状態です。
	 * @return 変更先として指定できる契約の状態を返します。
	 * @throws IllegalArgumentException 値がACTIVEとSTOPPEDのいずれにも一致しない場合です。
	 */
	private static ContractStatus parseContractStatusForUpdate(String value) {
		if(ContractStatus.ACTIVE.name().equals(value)) {
			return ContractStatus.ACTIVE;
		}
		if(ContractStatus.STOPPED.name().equals(value)) {
			return ContractStatus.STOPPED;
		}
		throw new IllegalArgumentException("不正な状態です。");
	}
	
	/**
	 * 検索対象が見つからない場合に404を返します。
	 * 
	 * @param <T> 検索対象の型です。
	 * @param value 検証対象の値です。
	 * @return 存在を確認した値を返します。
	 * @throws ResponseStatusException 検索対象が存在しない場合です。
	 */
	private static <T> T requireFound(T value) {
		if(value == null) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		return value;
	}
	
	/**
	 * 更新件数が1件でなければ競合として扱います。
	 * 
	 * @param count 更新した行数です。
	 * @throws ResponseStatusException 更新件数が1件でない場合です。
	 */
	private static void requireSingleRowUpdated(int count) {
		if(count != 1) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "更新済みのデータです。");
		}
	}
}
