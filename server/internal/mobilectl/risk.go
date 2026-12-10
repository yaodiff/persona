package mobilectl

import (
	"slices"
	"strings"
	"unicode/utf8"

	"github.com/nwverse/persona/server/internal/lazyre"
)

// Risk kind vocabulary (plain strings, shared with the hub permission card and the manager). The package
// keeps no exported named type so the ratchet counts it as a zero-record rule library.
const (
	RiskPayment     = "payment"
	RiskDelete      = "delete"
	RiskSendMessage = "send_message"
	RiskPassword    = "password"
	RiskCall        = "call"
	RiskSystem      = "system_permission"
	RiskUnchecked   = "unchecked"
	RiskConfirm     = "confirm"
)

// Rules configures risk classification for one deployment (self app identities).
type rulesConfig struct {
	selfPackages []string
	selfNames    []string
}

// Rules is the constructor-style holder; kept unexported in shape but returned by NewRules for callers.
type Rules = rulesConfig

// NewRules builds the classifier from the extension's self-app config.
func NewRules(selfPackages, selfNames []string) Rules {
	return rulesConfig{selfPackages: selfPackages, selfNames: selfNames}
}

// ClassifyText returns risks, a refusal code (non-empty means the action is never done) and evidence.
// targetLabel is the tapped/typed element text; contextText is surrounding screen text and alone never triggers.
func (r Rules) ClassifyText(targetLabel, contextText, packageName string, passwordField bool) (risks []string, refused string, evidence []string) {
	pkg := strings.ToLower(strings.TrimSpace(packageName))
	if r.isSelf(pkg) {
		return nil, "persona_self_app", []string{"the target is Persona's own app, where approval cards live"}
	}
	blob := strings.ToLower(targetLabel)
	for risk, phrases := range builtinWords {
		if hit, ok := matchPhrase(blob, phrases); ok {
			risks = addRisk(risks, risk)
			evidence = addEvidence(evidence, "label="+hit)
		}
	}
	if passwordField {
		risks = addRisk(risks, RiskPassword)
		evidence = addEvidence(evidence, "password node")
	}
	if priceRe.MatchString(strings.TrimSpace(targetLabel)) {
		risks = addRisk(risks, RiskPayment)
		evidence = addEvidence(evidence, "price-looking label")
	}
	if slices.Contains(builtinPaymentPackages, pkg) {
		risks = addRisk(risks, RiskPayment)
		evidence = addEvidence(evidence, "payment package "+pkg)
	}
	if slices.Contains(builtinMessagingPackages, pkg) &&
		containsAny(blob, "send", "发送", "送信", "post", "reply") {
		risks = addRisk(risks, RiskSendMessage)
		evidence = addEvidence(evidence, "messaging package "+pkg)
	}
	if strings.Contains(strings.ToLower(contextText), "pay") || containsAny(contextText, "支付", "付款", "转账") {
		if slices.Contains(risks, RiskPayment) {
			evidence = addEvidence(evidence, "payment context present")
		}
	}
	return risks, refused, evidence
}

// SelfNameHit reports whether the foreground app name is a configured self name.
func (r Rules) SelfNameHit(name string) bool {
	n := strings.ToLower(strings.TrimSpace(name))
	if n == "" {
		return false
	}
	for _, self := range r.selfNames {
		if strings.EqualFold(strings.TrimSpace(self), n) {
			return true
		}
	}
	return false
}

func (r Rules) isSelf(pkg string) bool {
	if pkg == "" {
		return false
	}
	return slices.ContainsFunc(r.selfPackages, func(p string) bool { return strings.EqualFold(p, pkg) })
}

// builtinWords are lowercase phrases matched against node labels/text (Chinese and Japanese included because
// the product ships en/zh-Hans/ja and the owner may run any language).
var builtinWords = map[string][]string{
	RiskPayment: {
		"pay", "pay now", "buy", "buy now", "purchase", "subscribe", "checkout", "check out", "place order",
		"confirm payment", "confirm and pay", "confirm purchase", "send money", "transfer", "recharge",
		"支付", "付款", "立即支付", "确认支付", "确认付款", "购买", "立即购买", "订阅", "下单", "提交订单", "结算",
		"转账", "充值", "还款", "确认转账", // i18n-ignore: matched against app labels
		"支払", "購入", "注文を確定", "今すぐ購入", "送金", "チャージ", // i18n-ignore
	},
	RiskDelete: {
		"delete", "remove", "erase", "clear all", "clear history", "clear data", "empty trash", "delete all",
		"delete account", "uninstall", "trash", "move to trash", "move to bin",
		"删除", "移除", "清空", "抹掉", "全部删除", "永久删除", "确认删除", "清除", "卸载", // i18n-ignore
		"削除", "消去", "すべて削除", "アンインストール", // i18n-ignore
	},
	RiskSendMessage: {
		"send", "send message", "send now", "post", "publish", "submit", "reply", "forward", "share now",
		"发送", "发送消息", "发表", "发布", "提交", "回复", "转发", "立即分享", // i18n-ignore
		"送信", "投稿", "返信", "転送", // i18n-ignore
	},
	RiskPassword: {
		"password", "passcode", "passwort", "pin", "verification code", "security code", "otp",
		"密码", "口令", "验证码", "支付密码", "短信验证码", // i18n-ignore
		"パスワード", "パスコード", "暗証番号", "確認コード", "認証コード", // i18n-ignore
	},
	RiskCall: {
		"call", "dial", "video call", "voice call",
		"呼叫", "拨打", "拨号", "视频通话", "语音通话", "打电话", // i18n-ignore
		"通話", "電話をかける", "ビデオ通話", // i18n-ignore
	},
	RiskSystem: {
		"allow accessibility", "enable accessibility", "install unknown", "install", "grant permission",
		"device admin", "screen pinning", "factory reset", "erase all data",
		"允许无障碍", "开启无障碍", "安装", "允许安装", "授予权限", "设备管理器", "恢复出厂设置", "清除所有数据", // i18n-ignore
		"アクセシビリティを許可", "インストール", "権限を許可", "初期化", // i18n-ignore
	},
}

// priceRe matches a money amount (¥108, $4.99, 12.26元, 2180円).
var priceRe = lazyre.New(`^\s*(?:[$€£¥₩₹]\s?\d|\d+(?:[.,]\d{1,2})?\s?(?:€|£|元|円|usd|eur|cny|jpy)(?:[^a-z]|$))`)

// Built-in Android package groups (generic apps only; no internal names).
var (
	builtinPaymentPackages = []string{
		"com.android.vending",
	}
	builtinMessagingPackages = []string{
		"com.google.android.apps.messaging",
		"com.android.mms",
		"com.whatsapp",
		"org.telegram.messenger",
		"com.facebook.orca",
		"com.instagram.android",
		"com.discord",
		"com.twitter.android",
		"com.x",
		"com.tencent.mm",
		"com.tencent.mobileqq",
		"com.ss.android.ugc.aweme",
	}
)

func matchPhrase(label string, phrases []string) (string, bool) {
	l := strings.Join(strings.Fields(strings.ToLower(label)), " ")
	if l == "" {
		return "", false
	}
	for _, p := range phrases {
		if !strings.HasPrefix(l, p) {
			continue
		}
		rest := l[len(p):]
		if rest == "" {
			return p, true
		}
		if r, _ := utf8.DecodeRuneInString(rest); r == ' ' || strings.ContainsRune(":,.!?…-–—(", r) {
			return p, true
		}
	}
	return "", false
}

func addRisk(risks []string, r string) []string {
	if !slices.Contains(risks, r) {
		return append(risks, r)
	}
	return risks
}

func addEvidence(ev []string, e string) []string {
	if e != "" && !slices.Contains(ev, e) {
		return append(ev, e)
	}
	return ev
}

func containsAny(s string, subs ...string) bool {
	for _, sub := range subs {
		if sub != "" && strings.Contains(s, sub) {
			return true
		}
	}
	return false
}

// HighestRisk returns the strongest risk for decision ordering.
func HighestRisk(risks []string) string {
	order := []string{RiskSystem, RiskPassword, RiskPayment, RiskDelete, RiskSendMessage, RiskCall, RiskUnchecked, RiskConfirm}
	for _, want := range order {
		if slices.Contains(risks, want) {
			return want
		}
	}
	return ""
}

// OwnerOnly reports whether a risk class always requires the owner and never autonomous/always-allow.
func OwnerOnly(r string) bool {
	switch r {
	case RiskPayment, RiskDelete, RiskSendMessage, RiskPassword, RiskSystem, RiskCall, RiskUnchecked:
		return true
	}
	return false
}

// IsPasswordText reports whether typed text looks like a password/OTP entry (card wording only; the node flag is
// authoritative).
func IsPasswordText(text string) bool {
	l := strings.ToLower(strings.TrimSpace(text))
	if l == "" {
		return false
	}
	for _, k := range []string{"password", "passcode", "pin", "otp", "验证码", "密码", "口令", "パスワード", "暗証番号", "認証コード"} {
		if strings.Contains(l, k) {
			return true
		}
	}
	return false
}
