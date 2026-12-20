package jp.keepia.domain;
/**
 * 顧客がサービスを利用する契約の状態を表す列挙型です。
 * <p>
 * DBの{@code contracts.status } には列挙型の名前音文字列として保存します。
 * 列挙値の名前を変更する場合は、DBのCHECK制約と既存の保存値を確認し、
 * データベースマイグレーションの要否を判断します。
 */
public enum ContractStatus {
	
	/** 契約が有効な状態です。 */
	ACTIVE,
	
	/** 契約を呈している状態です。 */
	STOPPED

}
