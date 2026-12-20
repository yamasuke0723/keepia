package jp.keepia.management;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;

import jp.keepia.domain.UserRole;
import jp.keepia.security.AccessScope;
import jp.keepia.security.AccountPrincipal;

/**
 * テナント、利用者、顧客、サービス、営業時間カレンダーおよび契約の管理画面への
 * リクエストを受け付けるControllerです。
 * <p>
 * 一覧画面へのGETでは、ログイン中の利用者の認証情報から操作範囲を組み立て、
 * {@link ManagementService} から取得したデータをモデルに設定して、ビュー名を返します。
 * たとえば、契約画面では契約一覧に加え、フォームで選択できる
 * 顧客・サービス・カレンダーの版を渡します。
 * <p>
 * フォームからのPOSTでは、対象のIDや入力値をServiceに渡します。
 * 権限の判定、業務ルールの検証、更新のトランザクション管理はServiceが担当し、
 * 処理が成功すると、このControllerが対応する一覧画面へリダイレクトします。
 * <p>
 * 入力値の検証でIllegalArgumentExceptionが発生した場合は、そのメッセージをHTTP400の
 * エラー画面に表示します。データ整合性違反の場合は、HTTP409とし、画面には定型の案内を表示します。
 */
@Controller
@RequestMapping("/manage")
public class ManagementController {
	
	/** 管理操作を実行するサービスです。 */
	private final ManagementService service;
	
	/**
	 * 管理操作のServiceを受け取ります。
	 * 
	 * @param service 管理操作を実行するサービスです。
	 */
	public ManagementController(ManagementService service) {
		this.service = service;
	}
	
	/**
	 * 管理トップを表示します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param model 画面へ渡す属性を格納するModelです。
	 * @return 管理トップ画面のビュー名を返します。
	 */
	@GetMapping
	public String showManagementHome(@AuthenticationPrincipal AccountPrincipal principal, Model model) {
		AccessScope scope = createAccessScope(principal);
		service.requireManager(scope);
		model.addAttribute("operator", scope.isOperator());
		model.addAttribute("tenantId", scope.tenantId());
		return "management/index";
	}
	
	/**
	 * OPERATORが会社一覧を表示します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
     * @param model 画面へ渡す属性を格納するモデルです。
     * @return テナント一覧画面のビュー名を返します。
	 */
	@GetMapping("/tenants")
	public String showTenantList(@AuthenticationPrincipal AccountPrincipal principal, Model model) {
		model.addAttribute("tenants", service.listAllTenants(createAccessScope(principal)));
		return "management/tenants";
	}
	
	/**
	 * OPERATORが会社を追加します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param name テナントの名称です。
	 * @return テナント一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants")
	public String createTenant(@AuthenticationPrincipal AccountPrincipal principal,
			@RequestParam String name) {
		service.createTenant(createAccessScope(principal), name);
		return "redirect:/manage/tenants";
	}
	
	/**
	 * OPERATORが会社名を変更します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param name テナントの名称です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/rename")
	public String renameTenant(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @RequestParam long version, @RequestParam String name) {
		service.renameTenant(createAccessScope(principal), tenantId, version, name);
		return "redirect:/manage/tenants";
	}
	
	/**
	 * OPERATORが会社の状態を変更します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 設定する状態です。 
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/status")
	public String changeTenantStatus(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @RequestParam long version, @RequestParam String status) {
		service.setTenantStatus(createAccessScope(principal), tenantId, version, status);
		return "redirect:/manage/tenants";
	}
	
	/**
	 * 会社の利用者一覧と登録フォームを表示します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param model 画面へ渡す属性を格納するModelです。
	 * @return 利用者一覧画面のビュー名を返します。
	 */
	@GetMapping("/tenants/{tenantId}/users")
	public String showUserList(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, Model model) {
		addListAttributes(model, principal, tenantId);
		model.addAttribute("users", service.listUsersForTenant(createAccessScope(principal), tenantId));
		if(!createAccessScope(principal).isOperator()) {
			model.addAttribute("customers", service.listCustomersForTenant(createAccessScope(principal), tenantId));
		}
		return "management/users";
	}
	
	/**
	 * 利用者を新規登録します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param customerId 関連する顧客のIDです。
	 * @param email 利用者のログインメールアドレスです。
	 * @param displayName 利用者の表示名です。
	 * @param role 新規利用者に割り当てる権限です。
	 * @param password 登録時に受け取った初期パスワードです。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/users")
	public String createUser(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @RequestParam(required = false) UUID customerId,
			@RequestParam String email, @RequestParam String displayName,
			@RequestParam UserRole role, @RequestParam String password) {
		service.createUser(createAccessScope(principal), tenantId, customerId,
				email, displayName, role, password);
		return buildListRedirect(tenantId, "users");
	}
	
	/**
	 * 利用者の状態を変更します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param userId 対象利用者のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 設定する状態です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/users/{userId}/status")
	public String changeUserStatus(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @PathVariable UUID userId,
			@RequestParam long version, @RequestParam String status) {
		service.setUserStatus(createAccessScope(principal), tenantId, userId, version, status);
		return buildListRedirect(tenantId, "users");
	}
	
	/**
	 * 顧客一覧と登録フォームを表示します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param model 画面へ渡す属性を格納するModelです。
	 * @return 顧客一覧画面のビュー名を返します。
	 */
	@GetMapping("/tenants/{tenantId}/customers")
	public String showCustomerList(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, Model model) {
		addListAttributes(model, principal, tenantId);
		model.addAttribute("customers", service.listCustomersForTenant(createAccessScope(principal), tenantId));
		return "management/customers";
	}
	
	/**
	 * 顧客を追加します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param name 顧客の名称です。
	 * @param email 顧客の連絡先メールアドレスです。
	 * @param phone 顧客の連絡先電話番号です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/customers")
	public String createCustomer(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @RequestParam String name,
			@RequestParam String email, @RequestParam(required = false) String phone) {
		service.createCustomer(createAccessScope(principal), tenantId, name, email, phone);
		return buildListRedirect(tenantId, "customers");
	}
	
	/**
	 * 顧客の名称と連絡先を更新します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象顧客のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param name 顧客の名称です。
	 * @param email 顧客の連絡先メールアドレスです。
	 * @param phone 顧客の連絡先電話番号です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/customers/{id}/update")
	public String updateCustomer(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @PathVariable UUID id, @RequestParam long version,
			@RequestParam String name, @RequestParam String email,
			@RequestParam(required = false) String phone) {
		service.updateCustomer(createAccessScope(principal), tenantId, id, version, name, email, phone);
		return buildListRedirect(tenantId, "customers");
	}
	
	/**
	 * 顧客の状態を変更します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象顧客のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 設定する状態です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/customers/{id}/status")
	public String changeCustomerStatus(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @PathVariable UUID id,
			@RequestParam long version, @RequestParam String status) {
		service.setCustomerStatus(createAccessScope(principal), tenantId, id, version, status);
		return buildListRedirect(tenantId, "customers");
	}
	
	/**
	 * サービス一覧と登録フォームを表示します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param model 画面へ渡す属性を格納するモデルです。
	 * @return サービス一覧画面のビュー名を返します。
	 */
	@GetMapping("/tenants/{tenantId}/services")
	public String showServiceList(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, Model model) {
		addListAttributes(model, principal, tenantId) ;
		model.addAttribute("services", service.listServicesForTenant(createAccessScope(principal), tenantId));
		return "management/services";
	}
	
	/**
	 * サービスを追加します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param name サービスの名称です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/services")
	public String createService(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @RequestParam String name) {
		service.createService(createAccessScope(principal), tenantId, name);
		return buildListRedirect(tenantId, "services");
	}
	
	/**
	 * サービス名を更新します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象サービスのIDです。 
	 * @param version 更新時に照合するバージョン番号です。 
	 * @param name サービスの名称です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/services/{id}/rename")
	public String renameService(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @PathVariable UUID id,
			@RequestParam long version, @RequestParam String name) {
		service.renameService(createAccessScope(principal), tenantId, id, version, name);
		return buildListRedirect(tenantId, "services");
	}
	
	/**
	 * サービスの状態を変更します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象サービスのIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 設定する状態です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/services/{id}/status")
	public String changeServiceStatus(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @PathVariable UUID id,
			@RequestParam long version, @RequestParam String status) {
		service.setServiceStatus(createAccessScope(principal), tenantId, id, version, status);
		return buildListRedirect(tenantId, "services");
	}
	
	/**
	 * カレンダーの版一覧と登録フォームを表示します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param model 画面へ渡す属性を格納するモデルです。
	 * @return カレンダー一覧画面のビュー名を返します。
	 */
	@GetMapping("/tenants/{tenantId}/calendars")
	public String showCalendarVersionList(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, Model model) {
		addListAttributes(model, principal, tenantId);
		model.addAttribute("calendars", service.listCalendarVersionsForTenant(createAccessScope(principal), tenantId));
		return "management/calendars";
	}
	
	/**
	 * 月曜から金曜の営業時間を新しいカレンダー版として登録します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param name カレンダーの名称です。
	 * @param opensAt 営業開始時刻です。
	 * @param closesAt 営業終了時刻です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/calendars")
	public String createCalendar(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @RequestParam String name,
			@RequestParam LocalTime opensAt, @RequestParam LocalTime closesAt) {
		service.createCalendar(createAccessScope(principal), tenantId, name, opensAt, closesAt);
		return buildListRedirect(tenantId, "calendars");
	}
	
	/**
	 * 契約一覧と新規登録・改訂フォームを表示します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param model 画面へ渡す属性を格納するモデルです。
	 * @return 契約一覧画面のビュー名を返します。
	 */
	@GetMapping("/tenants/{tenantId}/contracts")
	public String showContractList(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, Model model) {
		addListAttributes(model, principal, tenantId);
		AccessScope scope = createAccessScope(principal);
		model.addAttribute("contracts", service.listContractsForTenant(scope, tenantId));
		model.addAttribute("customers", service.listCustomersForTenant(scope, tenantId));
		model.addAttribute("services", service.listServicesForTenant(scope, tenantId));
		model.addAttribute("calendars", service.listCalendarVersionsForTenant(scope, tenantId));
		return "management/contracts";
	}
	
	/**
	 * 契約を初版とともに登録します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param customerId 関連する顧客のIDです。
	 * @param serviceId 契約対象サービスのIDです。
	 * @param calendarId 適用する営業時間カレンダーの版IDです。
	 * @param startsOn 契約開始日です。
	 * @param endsOn 契約終了日(無期限の場合はnull)です。
	 * @param targetMinutes 契約で定めた目標時間(分)です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/contracts")
	public String createContract(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @RequestParam UUID customerId,
			@RequestParam UUID serviceId, @RequestParam UUID calendarId,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startsOn,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
				LocalDate endsOn,
			@RequestParam int targetMinutes) {
		service.createContract(createAccessScope(principal), tenantId, customerId, serviceId, calendarId,
				startsOn, endsOn, targetMinutes);
		return buildListRedirect(tenantId, "contracts");
	}
	
	/**
	 * 契約の新しい版を作成します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象契約のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param calendarId 適用する営業時間カレンダーの版IDです。
	 * @param startsOn 契約開始日です。
	 * @param endsOn 契約終了日(無期限の場合はnull)です。
	 * @param targetMinutes 契約で定めた目標時間(分)です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/contracts/{id}/revise")
	public String reviseContract(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @PathVariable UUID id, @RequestParam long version,
			@RequestParam UUID calendarId,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startsOn,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
				LocalDate endsOn,
			@RequestParam int targetMinutes) {
		service.reviseContract(createAccessScope(principal), tenantId, id, version,
				calendarId, startsOn, endsOn, targetMinutes);
		return buildListRedirect(tenantId, "contracts");
	}
	
	/**
	 * 契約を停止または再開します。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 * @param id 対象契約のIDです。
	 * @param version 更新時に照合するバージョン番号です。
	 * @param status 設定する状態です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	@PostMapping("/tenants/{tenantId}/contracts/{id}/status")
	public String changeContractStatus(@AuthenticationPrincipal AccountPrincipal principal,
			@PathVariable UUID tenantId, @PathVariable UUID id, 
			@RequestParam long version, @RequestParam String status) {
		service.setContractStatus(createAccessScope(principal), tenantId, id, version, status);
		return buildListRedirect(tenantId, "contracts");
	}
	
	/**
	 * 不正な入力を安全なメッセージで表示します。
	 * 
	 * @param error 画面に表示する入力エラーです。
	 * @param model 画面へ渡す属性を格納するモデルです。
	 * @return 管理画面用のエラービュー名を返します。
	 */
	@ExceptionHandler(IllegalArgumentException.class)
	@ResponseStatus(HttpStatus.BAD_REQUEST)
	public String handleInvalidInput(IllegalArgumentException error, Model model) {
		model.addAttribute("message", error.getMessage());
		return "management/error";
	}
	
	/**
	 * DB制約違反の内部情報を画面に出さず、更新失敗を表示します。
	 * 
	 * @param model 画面へ渡す属性を格納するモデルです。
	 * @return 管理画面用のエラービュー名を返します。
	 */
	@ExceptionHandler(DataIntegrityViolationException.class)
	@ResponseStatus(HttpStatus.CONFLICT)
	public String handleDataConflict(Model model) {
		model.addAttribute("message", "登録内容が既存データやDBの制約と競合しました。");
		return "management/error";
	}
	
	/**
	 * 認証情報から改ざん不能なアクセス範囲を作ります。
	 * 
	 * @param principal ログイン中の利用者の認証情報です。
	 * @return 認証情報から生成したアクセス範囲を返します。
 	 */
	private static AccessScope createAccessScope(AccountPrincipal principal) {
		return AccessScope.from(principal);
	}
	
	/**
	 * 更新成功後に戻る一覧URLを組み立てます。
	 * 
	 * @param tenantId 操作対象のテナントIDです。
	 * @param section 戻り先となる管理画面のパス区分です。
	 * @return 対象の一覧画面へのリダイレクト指定を返します。
	 */
	private static String buildListRedirect(UUID tenantId, String section) {
		return "redirect:/manage/tenants/" + tenantId + "/" + section;
	}
	
	/**
	 * 一覧画面に共通の表示情報を設定します。
	 * 
	 * @param model 画面へ渡す属性を格納するModelです。
	 * @param principal ログイン中の利用者の認証情報です。
	 * @param tenantId 操作対象のテナントIDです。
	 */
	private void addListAttributes(Model model, AccountPrincipal principal, UUID tenantId) {
		AccessScope scope = createAccessScope(principal);
		service.requireManager(scope);
		//tenantIdの認可は各Serviceの一覧取得で行います。
		model.addAttribute("tenantId", tenantId);
		model.addAttribute("operator", scope.isOperator());
	}
}
