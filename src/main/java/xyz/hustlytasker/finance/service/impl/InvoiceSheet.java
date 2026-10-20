package xyz.hustlytasker.finance.service.impl;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.finance.dto.request.CreateInvoiceRequest;
import xyz.hustlytasker.portal.pdf.InvoiceFigures;
import xyz.hustlytasker.task.entity.Task;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Invoice editor (2026-10-17, V99) — the ONE place the figures of an edited sheet are computed and its texts cleaned, used by
 * {@code InvoiceServiceImpl.calculateInvoicePreview} and {@code createInvoiceRecord} alike (D8: the preview shows exactly
 * what create commits). Pure functions, no Spring, so the money rules have plain unit tests.
 *
 * <p><b>Money, in order</b> ({@code round} = HALF_UP to the currency's scale: 0 decimals for the dong, 2 otherwise —
 * {@link InvoiceFigures#scaleOf}):
 * <ol>
 *   <li>line amount = {@code round(quantity × unitPrice × (100 − lineDiscount%) / 100)};</li>
 *   <li>subtotal = Σ line amounts;</li>
 *   <li>discount = {@code round(subtotal × discount% / 100)} when a percent was given, else {@code round(discountAmount)},
 *       which may not exceed the subtotal (1632);</li>
 *   <li>tax = {@code round((subtotal − discount) × tax% / 100)};</li>
 *   <li>amount before deposit = {@code max(0, subtotal − discount + tax)} — what the deposit is capped at
 *       ({@code InvoiceServiceImpl.expectedDepositDeduction}); without discount or tax this is the subtotal, exactly the
 *       pre-editor rule;</li>
 *   <li>total due = amount before deposit − deposit actually deducted (never negative), written by the service.</li>
 * </ol>
 *
 * <p><b>Without {@code items}</b> (pre-editor callers) the lines are the tasks at their stored price, unrounded, one per task
 * in the order of {@code taskIds} — byte for byte what Giai đoạn C saved.
 *
 * <p><b>Text</b> is plain and composed (Unicode NFC): control characters are dropped, line breaks kept (CRLF folded to LF), ends trimmed, blanks become
 * null, overlong text is cut at the field's limit. Nothing here is HTML — the PDF (OpenPDF phrases) and the portal (React
 * text) print it verbatim, so no markup can reach a client.
 *
 * <p><b>Errors.</b> A sheet that cannot be computed throws at once: no line (1628), an unusable line (1630), a discount
 * above the subtotal (1632). A field that is merely malformed (1631/1633) is collected as an {@link Issue} with its path:
 * the preview returns the list next to the figures, create throws the first one ({@link Sheet#requireNoIssues()}).
 */
final class InvoiceSheet {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final Pattern CONTROL = Pattern.compile("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]");
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final Pattern INVOICE_NUMBER = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._/-]{0,39}$");
    /** How far from today the issue date may be moved (either way). */
    static final int ISSUE_DATE_WINDOW_DAYS = 366;

    private InvoiceSheet() {
    }

    /** One computed line of the sheet. {@code taskId} null = a free line. */
    record Line(String taskId, String description, int quantity, BigDecimal unitPrice, BigDecimal discountPercent,
                BigDecimal amount, int sortOrder, String groupLabel) {
    }

    /** The figures above the deposit line, rounded to {@code scale} decimals. */
    record Totals(BigDecimal subtotal, BigDecimal discountPercent, BigDecimal discountAmount, BigDecimal taxPercent,
                  BigDecimal taxAmount, BigDecimal amountBeforeDeposit) {
    }

    /** A cleaned name / address / email block; every field nullable. */
    record Party(String name, String address, String email) {
        static final Party EMPTY = new Party(null, null, null);

        boolean isEmpty() {
            return name == null && address == null && email == null;
        }
    }

    /**
     * The cleaned texts of the sheet (the money is in {@link Totals}). Every field nullable = its default. A malformed field
     * is null here and named in {@link Sheet#issues()}.
     */
    record Texts(String invoiceNumber, String title, String dueDateLabel, String poReference, String notes, String terms,
                 String paymentLink, String currency, Party billTo, Party issuer) {
    }

    /** A malformed field: its path in the request ({@code paymentLink}, {@code billTo.email}, ...) and the code create raises. */
    record Issue(String field, ErrorCode code) {
        AppException toException() {
            return AppException.onField(code, field);
        }
    }

    /**
     * The whole sheet as the server computes it.
     *
     * @param currency the currency printed before every figure (the sheet's, else the billing profile's as stored); null =
     *                 none
     * @param scale    the decimals money is rounded to for {@code currency}
     * @param issueDate the issue date the invoice gets ({@code request.issueDate}, else {@code now})
     * @param issues    malformed fields, in a fixed order; empty = create accepts the sheet
     */
    record Sheet(List<Line> lines, Totals totals, Texts texts, String currency, int scale, LocalDateTime issueDate,
                 List<Issue> issues) {

        /** Create's rule: the first issue, if any, is thrown — nothing has been written yet. */
        void requireNoIssues() {
            if (!issues.isEmpty()) {
                throw issues.getFirst().toException();
            }
        }

        /** The selected tasks no line names (claimed all the same: several tasks billed by one free line). */
        List<String> unlinedTaskIds(List<String> taskIds) {
            Set<String> named = lines.stream().map(Line::taskId).filter(Objects::nonNull).collect(Collectors.toSet());
            return taskIds == null ? List.of()
                    : taskIds.stream().filter(id -> id != null && !named.contains(id)).distinct().toList();
        }
    }

    /**
     * Computes the sheet of {@code request}: lines, figures, cleaned texts and the malformed fields.
     *
     * @param tasks           the selected tasks, in the order of {@code request.taskIds} (the service loads and checks them)
     * @param profileCurrency the billing profile's currency (the default of {@code request.currency})
     * @param now             the server's now (the issue date when none is given, and the centre of its window)
     */
    static Sheet compute(CreateInvoiceRequest request, List<Task> tasks, String profileCurrency, LocalDateTime now) {
        // Final review 2026-10-19: no arithmetic on a number with absurd digits (see CreateInvoiceRequest.MAX_DECIMALS) —
        // bean validation refuses them on the HTTP routes; this guards every other caller of the service.
        if (!bounded(request.getRequestedDepositDeduction(), 13)) {
            throw AppException.onField(ErrorCode.BAD_REQUEST, "requestedDepositDeduction");
        }
        List<Issue> issues = new ArrayList<>();
        Texts texts = texts(request, issues);
        // The billing profile's currency is kept as stored (the snapshot always froze it raw); only an override typed on the
        // sheet is cleaned and bounded. Final review 2026-10-19: except a dong typed as a symbol ("₫", "Đ", "VNĐ"), frozen as
        // "VND", what the editor shows — decided while the PDF font could not print "₫"; the embedded Noto Sans now can, and
        // the rule is kept so new invoices and the paper read the same as those issued since (an open product point).
        String currency = texts.currency() != null ? texts.currency()
                : profileCurrency == null || profileCurrency.isBlank() ? null : printableDong(profileCurrency.trim());
        int scale = InvoiceFigures.scaleOf(currency);
        List<Line> lines = lines(request, tasks, scale);
        Totals totals = totals(lines, request, scale);

        LocalDateTime issueDate = request.getIssueDate() == null ? now : request.getIssueDate();
        if (request.getIssueDate() != null && now != null
                && (issueDate.toLocalDate().isBefore(now.toLocalDate().minusDays(ISSUE_DATE_WINDOW_DAYS))
                    || issueDate.toLocalDate().isAfter(now.toLocalDate().plusDays(ISSUE_DATE_WINDOW_DAYS)))) {
            issues.add(new Issue("issueDate", ErrorCode.FINANCE_INVOICE_FIELD_INVALID));
        }
        if (request.getDueDate() != null && issueDate != null
                && request.getDueDate().toLocalDate().isBefore(issueDate.toLocalDate())) {
            issues.add(new Issue("dueDate", ErrorCode.FINANCE_INVOICE_DUE_BEFORE_ISSUE));
        }
        return new Sheet(lines, totals, texts, currency, scale, issueDate, List.copyOf(issues));
    }

    /** "VND" for a dong written with a symbol ("₫", "Đ", "VNĐ" — any case), else {@code currency} unchanged. */
    static String printableDong(String currency) {
        return InvoiceFigures.scaleOf(currency) == 0 ? "VND" : currency;
    }

    static BigDecimal round(BigDecimal v, int scale) {
        return zeroIfNull(v).setScale(scale, RoundingMode.HALF_UP);
    }

    static BigDecimal zeroIfNull(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /**
     * The lines of the sheet. With {@code request.items} each line is validated (1630 with its path) and its amount computed;
     * without, one line per selected task at the task's price (legacy). No line at all is 1628.
     *
     * @param tasks the selected tasks, in the order of {@code request.taskIds}
     */
    static List<Line> lines(CreateInvoiceRequest request, List<Task> tasks, int scale) {
        List<CreateInvoiceRequest.LineItem> items = request.getItems();
        if (items == null) {
            if (tasks.isEmpty()) {
                throw new AppException(ErrorCode.FINANCE_INVOICE_NO_LINES);
            }
            List<Line> legacy = new ArrayList<>();
            for (Task t : tasks) {
                legacy.add(new Line(t.getId(), t.getTitle(), 1, t.getJobPriceUSD(), null, t.getJobPriceUSD(), legacy.size(),
                        null));
            }
            return legacy;
        }
        if (items.isEmpty()) {
            throw new AppException(ErrorCode.FINANCE_INVOICE_NO_LINES);
        }
        Set<String> selected = request.getTaskIds() == null ? Set.of() : new HashSet<>(request.getTaskIds());
        Map<String, Task> byId = tasks.stream().collect(Collectors.toMap(Task::getId, Function.identity(), (a, b) -> a));
        List<Line> lines = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            CreateInvoiceRequest.LineItem it = items.get(i);
            String path = "items[" + i + "]";
            if (it == null) {
                throw AppException.onField(ErrorCode.FINANCE_INVOICE_LINE_INVALID, path);
            }
            String taskId = blankToNull(it.getTaskId());
            if (taskId != null && (!selected.contains(taskId) || !byId.containsKey(taskId))) {
                throw AppException.onField(ErrorCode.FINANCE_INVOICE_LINE_INVALID, path + ".taskId");
            }
            String description = text(it.getDescription(), CreateInvoiceRequest.DESCRIPTION_TEXT);
            if (description == null) {
                throw AppException.onField(ErrorCode.FINANCE_INVOICE_LINE_INVALID, path + ".description");
            }
            Integer quantity = it.getQuantity();
            if (quantity == null || quantity < 1 || quantity > 100_000) {
                throw AppException.onField(ErrorCode.FINANCE_INVOICE_LINE_INVALID, path + ".quantity");
            }
            BigDecimal unitPrice = it.getUnitPrice();
            if (unitPrice == null || !bounded(unitPrice, 13) || unitPrice.signum() < 0
                    || unitPrice.compareTo(new BigDecimal(CreateInvoiceRequest.MAX_MONEY)) > 0) {
                throw AppException.onField(ErrorCode.FINANCE_INVOICE_LINE_INVALID, path + ".unitPrice");
            }
            BigDecimal discount = it.getDiscountPercent();
            if (discount != null && (!bounded(discount, 3) || discount.signum() < 0 || discount.compareTo(HUNDRED) > 0)) {
                throw AppException.onField(ErrorCode.FINANCE_INVOICE_LINE_INVALID, path + ".discountPercent");
            }
            discount = discount == null || discount.signum() == 0 ? null : discount;
            lines.add(new Line(taskId, description, quantity, unitPrice, discount,
                    lineAmount(quantity, unitPrice, discount, scale), lines.size(),
                    text(it.getGroupLabel(), CreateInvoiceRequest.SHORT_TEXT)));
        }
        return lines;
    }

    /** {@code round(quantity × unitPrice × (100 − discount) / 100, scale)}; a null discount is none. */
    static BigDecimal lineAmount(int quantity, BigDecimal unitPrice, BigDecimal discountPercent, int scale) {
        BigDecimal gross = zeroIfNull(unitPrice).multiply(BigDecimal.valueOf(quantity));
        if (discountPercent == null || discountPercent.signum() == 0) {
            return round(gross, scale);
        }
        return round(gross.multiply(HUNDRED.subtract(discountPercent)).divide(HUNDRED, 12, RoundingMode.HALF_UP), scale);
    }

    /** The figures above the deposit line — see the class javadoc for the order of operations. */
    static Totals totals(List<Line> lines, CreateInvoiceRequest request, int scale) {
        BigDecimal subtotal = lines.stream().map(Line::amount).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal discountPercent = percentOrNull(request.getDiscountPercent(), "discountPercent");
        BigDecimal discountAmount;
        if (discountPercent != null) {
            discountAmount = round(subtotal.multiply(discountPercent).divide(HUNDRED, 12, RoundingMode.HALF_UP), scale);
        } else {
            BigDecimal asked = request.getDiscountAmount();
            if (asked != null && !bounded(asked, 13)) {
                throw AppException.onField(ErrorCode.BAD_REQUEST, "discountAmount");
            }
            if (asked != null && asked.signum() < 0) {
                throw AppException.onField(ErrorCode.FINANCE_INVOICE_DISCOUNT_TOO_LARGE, "discountAmount");
            }
            // No discount stays a bare 0, so a sheet without discount or tax keeps its subtotal's own scale (byte for byte
            // the pre-editor figures: totalDue = subtotal − deposit).
            discountAmount = asked == null || asked.signum() == 0 ? BigDecimal.ZERO : round(asked, scale);
            if (discountAmount.compareTo(subtotal) > 0) {
                throw AppException.onField(ErrorCode.FINANCE_INVOICE_DISCOUNT_TOO_LARGE, "discountAmount");
            }
        }
        BigDecimal taxPercent = percentOrNull(request.getTaxPercent(), "taxPercent");
        BigDecimal taxable = discountAmount.signum() == 0 ? subtotal : subtotal.subtract(discountAmount);
        BigDecimal taxAmount = taxPercent == null ? BigDecimal.ZERO
                : round(taxable.multiply(taxPercent).divide(HUNDRED, 12, RoundingMode.HALF_UP), scale);
        BigDecimal before = (taxAmount.signum() == 0 ? taxable : taxable.add(taxAmount)).max(BigDecimal.ZERO);
        return new Totals(subtotal, discountPercent, discountAmount, taxPercent == null ? BigDecimal.ZERO : taxPercent,
                taxAmount, before);
    }

    /** The cleaned texts; a malformed email, payment link, currency or custom number is recorded in {@code issues} (1633). */
    static Texts texts(CreateInvoiceRequest request, List<Issue> issues) {
        return new Texts(
                checked(issues, "invoiceNumber", () -> invoiceNumber(request.getInvoiceNumber())),
                text(request.getTitle(), CreateInvoiceRequest.SHORT_TEXT),
                text(request.getDueDateLabel(), CreateInvoiceRequest.SHORT_TEXT),
                text(request.getPoReference(), CreateInvoiceRequest.SHORT_TEXT),
                text(request.getNotes(), CreateInvoiceRequest.LONG_TEXT),
                text(request.getTerms(), CreateInvoiceRequest.LONG_TEXT),
                checked(issues, "paymentLink", () -> paymentLink(request.getPaymentLink())),
                checked(issues, "currency", () -> currency(request.getCurrency())),
                party(request.getBillTo(), "billTo", issues),
                party(request.getIssuer(), "issuer", issues));
    }

    /** Runs a field cleaner; a malformed value (1633 from the cleaner) becomes null and an {@link Issue} on {@code field}. */
    private static String checked(List<Issue> issues, String field, java.util.function.Supplier<String> cleaner) {
        try {
            return cleaner.get();
        } catch (AppException e) {
            issues.add(new Issue(field, e.getErrorCode()));
            return null;
        }
    }

    /** A custom number: trimmed, {@code [A-Za-z0-9][A-Za-z0-9._/-]{0,39}}; blank = none (the server generates one). */
    static String invoiceNumber(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        if (!INVOICE_NUMBER.matcher(value).matches()) {
            throw new AppException(ErrorCode.FINANCE_INVOICE_FIELD_INVALID);
        }
        return value;
    }

    /** A payment link: trimmed, absolute http(s) with a host, no whitespace, ≤ 500 chars; blank = none. */
    static String paymentLink(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        boolean http = lower.startsWith("https://") || lower.startsWith("http://");
        if (!http || value.length() > 500 || value.chars().anyMatch(c -> Character.isWhitespace(c) || c < 0x20 || c == 0x7F)) {
            throw new AppException(ErrorCode.FINANCE_INVOICE_FIELD_INVALID);
        }
        try {
            java.net.URI uri = new java.net.URI(value);
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw new AppException(ErrorCode.FINANCE_INVOICE_FIELD_INVALID);
            }
        } catch (java.net.URISyntaxException e) {
            throw new AppException(ErrorCode.FINANCE_INVOICE_FIELD_INVALID);
        }
        return value;
    }

    /** A currency symbol or code as printed before each figure (≤ 8 chars, one line); blank = the profile's. */
    static String currency(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = text(raw, 8);
        if (value == null || value.contains("\n") || raw.trim().length() > 8) {
            throw new AppException(ErrorCode.FINANCE_INVOICE_FIELD_INVALID);
        }
        return value;
    }

    static Party party(CreateInvoiceRequest.Party p, String path, List<Issue> issues) {
        if (p == null) {
            return Party.EMPTY;
        }
        return new Party(text(p.getName(), CreateInvoiceRequest.SHORT_TEXT),
                text(p.getAddress(), CreateInvoiceRequest.LONG_TEXT),
                checked(issues, path + ".email", () -> email(p.getEmail())));
    }

    /** A trimmed email of the shape {@code x@y.z}, ≤ 254 chars; blank = none; anything else 1633. */
    static String email(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        if (value.length() > 254 || !EMAIL.matcher(value).matches()) {
            throw new AppException(ErrorCode.FINANCE_INVOICE_FIELD_INVALID);
        }
        return value;
    }

    /**
     * Plain text for the sheet: control characters dropped, CRLF / CR folded to LF, every line's trailing blanks and the
     * whole text's ends trimmed, at most {@code max} chars; blank = null.
     */
    static String text(String raw, int max) {
        if (raw == null) {
            return null;
        }
        // Final review 2026-10-19: composed (NFC) so a letter typed as base + combining accent is ONE character — the form
        // the PDF font maps when it has the letter at all (é, ô, ...), and the form the portal and the paper show.
        String composed = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFC);
        String cleaned = CONTROL.matcher(composed.replace("\r\n", "\n").replace('\r', '\n')).replaceAll("")
                .replaceAll("[ \\t]+\\n", "\n").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() > max ? cleaned.substring(0, max).trim() : cleaned;
    }

    /**
     * Final review 2026-10-19 — {@code v} has at most {@code integerDigits} digits before the point and
     * {@link CreateInvoiceRequest#MAX_DECIMALS} after it (null is fine). Checked before any arithmetic: aligning the scale of
     * {@code 1E-999999999} with another number builds a billion-digit integer.
     */
    static boolean bounded(BigDecimal v, int integerDigits) {
        if (v == null) {
            return true;
        }
        return v.scale() <= CreateInvoiceRequest.MAX_DECIMALS && (long) v.precision() - v.scale() <= integerDigits;
    }

    private static String blankToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /** A percent as sent, null when absent or zero; outside 0..100 is a 400 on {@code field} (bean validation says so first). */
    private static BigDecimal percentOrNull(BigDecimal v, String field) {
        if (v == null || v.signum() == 0) {
            return null;
        }
        if (!bounded(v, 3) || v.signum() < 0 || v.compareTo(HUNDRED) > 0) {
            throw AppException.onField(ErrorCode.BAD_REQUEST, field);
        }
        return v;
    }
}
