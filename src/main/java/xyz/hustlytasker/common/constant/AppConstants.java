package xyz.hustlytasker.common.constant;

public class AppConstants {
    // Ngăn không cho khởi tạo class này (vì nó chỉ chứa hằng số static)
    private AppConstants() {}

    // 1. Phân trang mặc định
    public static final String DEFAULT_PAGE_NUMBER = "0";
    public static final String DEFAULT_PAGE_SIZE = "10";
    public static final String DEFAULT_SORT_BY = "createdAt";
    public static final String DEFAULT_SORT_DIRECTION = "desc";

    // 2. Định dạng ngày tháng
    public static final String DATE_FORMAT = "dd/MM/yyyy";
    public static final String DATE_TIME_FORMAT = "dd/MM/yyyy HH:mm:ss";
    public static final String TIME_ZONE_DEFAULT = "Asia/Ho_Chi_Minh";

    // 3. Regex kiểm tra tính hợp lệ
    // Regex cho số điện thoại Việt Nam (VD: 09x, 03x, 08x...)
    public static final String PHONE_REGEX = "^(0|\\+84)(\\s|\\.)?((3[2-9])|(5[689])|(7[06-9])|(8[1-689])|(9[0-46-9]))(\\d)(\\s|\\.)?(\\d{3})(\\s|\\.)?(\\d{3})$";
}