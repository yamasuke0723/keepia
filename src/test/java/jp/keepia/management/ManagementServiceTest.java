package jp.keepia.management;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;

import jp.keepia.domain.TenantStatus;
import jp.keepia.domain.UserRole;
import jp.keepia.domain.UserStatus;
import jp.keepia.management.ManagementStore.TenantRow;
import jp.keepia.management.ManagementStore.UserRow;
import jp.keepia.security.AccessPolicy;
import jp.keepia.security.AccessScope;

/**
 * 管理Serviceが操作者の権限・所属会社に応じて操作を制限し、
 * 登録や状態変更をStoreへ依頼することを検証します。
 * <p>
 * 権限判定には実際のAccessPolicyを使用します。ManagementStoreとPasswordEncoderには
 * Mockitoのモックを使用し、例外や保存処理に渡した引数をデータベース接続なしで確認します。
 */
@ExtendWith(MockitoExtension.class)
class ManagementServiceTest {
	
	/** 操作対象のテナントIDです。 */
	private static final UUID TENANT = UUID.randomUUID();
	
	/** 所属範囲外のテナントIDです。 */
	private static final UUID OTHER_TENANT = UUID.randomUUID();
	
	/** テストに使用する管理者IDです。 */
	private static final UUID ADMIN = UUID.randomUUID();
	
	/** テストに使用する担当者IDです。 */
	private static final UUID STAFF = UUID.randomUUID();
	
	/** 取得結果を設定し、更新時の引数を確認するStoreのモックです。 */
	@Mock
	private ManagementStore store;
	
	/** テストでハッシュ化の呼び出しを確認するエンコーダーです。 */
	@Mock
	private PasswordEncoder encoder;
	
	/** 管理操作を実行するサービスです。 */
	private ManagementService service;
	
	/** 各テストの前に実際の権限判定とモックの依存先を組み合わせてManagementServiceを生成します。 */
	@BeforeEach
	void setUp() {
		service = new ManagementService(store, new AccessPolicy(), encoder);
	}
	
	/**
	 * 保守会社の管理者が別の会社の利用者一覧を要求すると、
	 * AccessDeniedExceptionが発生することを確認します。
	 */
	@Test
	@DisplayName("他社の利用者一覧を拒否する")
	void rejectsAnotherTenant() {
		AccessScope scope = new AccessScope(ADMIN, TENANT, null, UserRole.ADMIN, 0);
		
		assertThatThrownBy(() -> service.listUsersForTenant(scope, OTHER_TENANT))
				.isInstanceOf(AccessDeniedException.class);
	}
	
	/**
	 * 担当者の所属情報で保守会社を作成すると、
	 * AccessDeniedExceptionが発生することを確認します。
	 */
	@Test
	@DisplayName("担当者による保守会社の作成を拒否する")
	void rejectsStaffManagerAccess() {
		AccessScope scope = new AccessScope(STAFF, TENANT, null, UserRole.STAFF, 0);
		
		assertThatThrownBy(() -> service.createTenant(scope, "会社"))
				.isInstanceOf(AccessDeniedException.class);
	}
	
	/**
	 * 保守会社の管理者が自社に別の管理者を追加しようとすると、
	 * IllegalArgumentExceptionが発生することを確認します。
	 */
	@Test
	@DisplayName("管理者による同じ会社の管理者追加を拒否する")
	void adminCannotCreateAdmin() {
		AccessScope scope = new AccessScope(ADMIN, TENANT, null, UserRole.ADMIN, 0);
		
		assertThatThrownBy(() -> service.createUser(scope, TENANT, null,
				"new@example.com", "管理者", UserRole.ADMIN, "LongPassword123!"))
				.isInstanceOf(IllegalArgumentException.class);
	}
	
	/**
	 * 管理者が自社の有効な担当者を停止すると、Serviceが状態更新をStoreに
	 * 依頼することを検証します。
	 * <p>
	 * 取得した担当者のID、更新前のバージョン3、変更後の状態{@code UserStatus.STOPPED}が
	 * Storeに渡されることを確認します。
	 */
	@Test
	@DisplayName("担当者の停止を対象IDと更新前のバージョンでStoreに依頼する")
	void delegatesStaffStatusUpdateToStore() {
		AccessScope scope = new AccessScope(ADMIN, TENANT, null, UserRole.ADMIN, 0);
		when(store.findUserByTenantIdAndId(TENANT, STAFF)).thenReturn(Optional.of(
				new UserRow(STAFF, TENANT, null, "staff@example.com", "担当者",
						UserRole.STAFF, UserStatus.ACTIVE, 3)));
		when(store.setUserStatus(TENANT, STAFF, 3, UserStatus.STOPPED)).thenReturn(1);
		
		service.setUserStatus(scope, TENANT, STAFF, 3, "STOPPED");
		
		verify(store).setUserStatus(TENANT, STAFF, 3, UserStatus.STOPPED);
	}
	
	/**
	 * 運営者が、保守会社に残った最後の有効な管理者を停止しようとする場合を検証します。
	 * <p>
	 * 有効な管理者が1のときにIllegalArgumentExceptionが発生し、
	 * 理由を示すメッセージに「最後」が含まれることを確認します。
	 */
	@Test
	@DisplayName("最後の有効な管理者の停止を拒否する")
	void rejectsStoppingLastAdmin() {
		AccessScope scope = new AccessScope(UUID.randomUUID(), null, null,
				UserRole.OPERATOR, 0);
		when(store.findUserByTenantIdAndId(TENANT, ADMIN)).thenReturn(Optional.of(
				new UserRow(ADMIN, TENANT, null, "admin@example.com", "管理者",
						UserRole.ADMIN, UserStatus.ACTIVE, 2)));
		when(store.countActiveAdmins(TENANT)).thenReturn(1);
		
		assertThatThrownBy(() -> service.setUserStatus(scope, TENANT, ADMIN, 2, "STOPPED"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("最後");
	}
	
	/**
	 * 管理者が有効な保守会社に担当者を登録する時、メールアドレスと初期パスワードが
	 * どう扱われるかを検証します。
	 * <p>
	 * 前後の空白を除いて小文字にしたメールアドレスと、エンコーダーが返したハッシュ値が、
	 * 担当者の役割とともにStoreへ渡されることを確認します。
	 */
	@Test
	@DisplayName("正規化したメールアドレスと初期パスワードのハッシュを保存処理に渡す")
	void hashesPasswordBeforeSaving() {
		AccessScope scope = new AccessScope(ADMIN, TENANT, null, UserRole.ADMIN, 0);
		when(store.findTenantById(TENANT)).thenReturn(Optional.of(
				new TenantRow(TENANT, "会社", TenantStatus.ACTIVE, 0)));
		when(encoder.encode("LongPassword123!")).thenReturn("bcrypt-hash");
		
		service.createUser(scope, TENANT, null, " NEW@Example.com ", "担当者",
				UserRole.STAFF, "LongPassword123!");
		verify(store).insertUser(any(UUID.class), eq(TENANT), eq(null),
				eq("new@example.com"), eq("担当者"), eq(UserRole.STAFF), eq("bcrypt-hash"));
	}
}
