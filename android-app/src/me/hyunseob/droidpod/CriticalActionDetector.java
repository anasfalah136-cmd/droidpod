package me.hyunseob.droidpod;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Classifies whether a target UI control represents a very important or
 * irreversible action (such as payment, transfer, purchase, or permanent
 * deletion) that merits a brief on-screen confirmation before execution.
 *
 * <p>Pure Java with no Android dependencies so it can be unit-tested cleanly.
 * Callers must never log the inspected UI text itself — only {@link Category}.
 */
final class CriticalActionDetector {
    enum Category {
        NONE,
        PAYMENT,
        TRANSFER,
        DESTRUCTIVE
    }

    private static final int MAX_LABEL_LEN = 96;

    // Benign navigation / history / info labels that contain payment words but do not spend money.
    private static final Pattern SAFE_LATIN = Pattern.compile(
            "\\b("
                    + "payment\\s+methods?|payment\\s+history|payment\\s+settings?|payment\\s+details?|"
                    + "purchase\\s+history|billing\\s+history|billing\\s+address|billing\\s+info|"
                    + "order\\s+history|transaction\\s+history|view\\s+receipt|download\\s+receipt|"
                    + "invoices?|receipts?|free\\s+trial|manage\\s+subscription|manage\\s+payments?|"
                    + "add\\s+payment\\s+method|saved\\s+cards?|price\\s+details?|"
                    + "m[eé]todos?\\s+de\\s+pago|historial\\s+de\\s+pagos?|historial\\s+de\\s+compras?"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final String[] SAFE_SUBSTRINGS = {
            // Arabic (normalized without diacritics / hamza variants)
            "طرق الدفع", "وسيله دفع", "وسائل الدفع", "سجل الدفع", "سجل المدفوعات",
            "سجل المشتريات", "سجل الطلبات", "سجل التحويلات", "الفواتير", "الايصالات",
            "اداره الاشتراك", "تفاصيل الفاتوره", "اضافه بطاقه", "مجاني",
            // Korean
            "결제 수단", "결제 내역", "구매 내역", "주문 내역", "이체 내역", "영수증",
            // Chinese
            "付款方式", "支付方式", "交易记录", "订单记录", "购买记录", "账单历史", "发票"
    };

    // High-confidence payment / checkout / purchase actions (Latin word boundaries).
    private static final Pattern PAYMENT_LATIN = Pattern.compile(
            "\\b("
                    + "pay|pay\\s+now|pay\\s+with|complete\\s+payment|confirm\\s+payment|confirm\\s+(&|and)\\s+pay|"
                    + "authorize\\s+payment|authorise\\s+payment|submit\\s+payment|make\\s+payment|send\\s+payment|"
                    + "buy|buy\\s+now|purchase|confirm\\s+purchase|complete\\s+purchase|checkout|check\\s+out|"
                    + "place\\s+order|place\\s+your\\s+order|confirm\\s+order|complete\\s+order|"
                    + "subscribe|subscribe\\s+now|start\\s+subscription|upgrade\\s+now|confirm\\s+subscription|"
                    + "donate|donate\\s+now|tip\\s+now|apple\\s+pay|google\\s+pay|samsung\\s+pay|paypal|"
                    + "pagar|pagar\\s+ahora|confirmar\\s+pago|comprar|comprar\\s+ahora|finalizar\\s+compra|realizar\\s+pedido"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final String[] PAYMENT_SUBSTRINGS = {
            // Arabic (normalized)
            "دفع", "ادفع", "اتمام الدفع", "تاكيد الدفع", "دفع الان", "تاكيد ودفع",
            "شراء", "اشتر", "اتمام الشراء", "تاكيد الشراء", "شراء الان",
            "تاكيد الطلب", "اتمام الطلب", "ارسال الطلب", "احجز وادفع", "سداد", "تسديد",
            "اشتراك الان", "تاكيد الاشتراك", "تبرع", "تبرع الان",
            // Korean
            "결제", "지금 결제", "결제하기", "결제 승인", "구매하기", "지금 구매", "주문하기", "구독하기",
            // Chinese
            "支付", "立即支付", "确认支付", "付款", "立即付款", "确认付款", "立即购买", "确认购买", "下单", "提交订单", "结算", "去结算"
    };

    // High-confidence money transfer actions.
    private static final Pattern TRANSFER_LATIN = Pattern.compile(
            "\\b("
                    + "send\\s+money|transfer|transfer\\s+now|confirm\\s+transfer|wire\\s+transfer|"
                    + "bank\\s+transfer|send\\s+funds|approve\\s+transaction|confirm\\s+transaction|"
                    + "sign\\s+(&|and)\\s+send|transferir|confirmar\\s+transferencia|enviar\\s+dinero"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final String[] TRANSFER_SUBSTRINGS = {
            // Arabic (normalized)
            "تحويل", "حول", "حواله", "تاكيد التحويل", "موافقه علي التحويل",
            "ارسال الاموال", "ارسال مبلغ", "اعتماد المعامله", "تاكيد المعامله",
            // Korean
            "송금", "이체", "송금 확인", "이체 확인", "송금하기", "이체하기",
            // Chinese
            "转账", "立即转账", "确认转账", "汇款"
    };

    // Irreversible destructive actions.
    private static final Pattern DESTRUCTIVE_LATIN = Pattern.compile(
            "\\b("
                    + "delete\\s+account|remove\\s+account|permanently\\s+delete|erase\\s+all|"
                    + "factory\\s+reset|reset\\s+(device|phone|all)|wipe\\s+(device|data)|"
                    + "cancel\\s+subscription|unsubscribe|uninstall|"
                    + "eliminar\\s+cuenta|borrar\\s+cuenta|restablecer\\s+de\\s+f[aá]brica|desinstalar"
                    + ")\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final String[] DESTRUCTIVE_SUBSTRINGS = {
            // Arabic (normalized)
            "حذف الحساب", "الغاء الحساب", "حذف نهائي", "مسح الكل", "اعاده ضبط المصنع",
            "ضبط المصنع", "الغاء الاشتراك", "الغاء التثبيت",
            // Korean
            "계정 삭제", "영구 삭제", "공장 초기화", "전체 삭제", "구독 해지", "구독 취소",
            // Chinese
            "注销账号", "删除账号", "永久删除", "恢复出厂设置", "清除所有数据", "取消订阅", "卸载"
    };

    private static final Pattern ARABIC_DIACRITICS = Pattern.compile("[\\u064B-\\u065F\\u0670\\u0640]");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");

    private CriticalActionDetector() {
    }

    /** Inspects visible label fields for a target control and returns the highest-severity match. */
    static Category detect(String... labels) {
        if (labels == null || labels.length == 0) return Category.NONE;
        Category best = Category.NONE;
        for (String raw : labels) {
            Category c = classifySingle(raw);
            if (c == Category.PAYMENT) return Category.PAYMENT;
            if (c == Category.TRANSFER) best = Category.TRANSFER;
            else if (c == Category.DESTRUCTIVE && best == Category.NONE) best = Category.DESTRUCTIVE;
        }
        return best;
    }

    static Category classifySingle(String raw) {
        if (raw == null) return Category.NONE;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_LABEL_LEN) return Category.NONE;
        String norm = normalize(trimmed);
        if (norm.isEmpty()) return Category.NONE;

        if (isSafeLabel(trimmed, norm)) return Category.NONE;

        if (PAYMENT_LATIN.matcher(trimmed).find() || containsAny(norm, PAYMENT_SUBSTRINGS)) {
            return Category.PAYMENT;
        }
        if (TRANSFER_LATIN.matcher(trimmed).find() || containsAny(norm, TRANSFER_SUBSTRINGS)) {
            return Category.TRANSFER;
        }
        if (DESTRUCTIVE_LATIN.matcher(trimmed).find() || containsAny(norm, DESTRUCTIVE_SUBSTRINGS)) {
            return Category.DESTRUCTIVE;
        }
        return Category.NONE;
    }

    private static boolean isSafeLabel(String raw, String norm) {
        if (SAFE_LATIN.matcher(raw).find()) return true;
        return containsAny(norm, SAFE_SUBSTRINGS);
    }

    private static boolean containsAny(String haystack, String[] needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    static String normalize(String s) {
        String out = ARABIC_DIACRITICS.matcher(s).replaceAll("");
        out = out.replace('أ', 'ا')
                .replace('إ', 'ا')
                .replace('آ', 'ا')
                .replace('ة', 'ه')
                .replace('ى', 'ي')
                .replace('ؤ', 'و')
                .replace('ئ', 'ي')
                .toLowerCase(Locale.ROOT);
        return MULTI_SPACE.matcher(out).replaceAll(" ").trim();
    }
}
