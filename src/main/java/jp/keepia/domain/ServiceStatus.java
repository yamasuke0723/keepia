package jp.keepia.domain;

/**
 * 契約の対象となるサービスの利用状態を表す列挙型です。
 * <p>
 * DBの{@code service.status} には列挙値の名前を文字列として保存します。
 * 列挙値の名前を変更する場合は、DBのCHECK制約と既存の保存値を確認し、
 * データベースマイグレーションの要否を判断します。
 */
public enum ServiceStatus {
	
	/** サービスを利用できる状態です。 */
	ACTIVE,
	
	/** サービスの利用を停止している状態です。 */
	STOPPED

}
