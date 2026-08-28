// F09 E3 — `portal` cần `R2Storage.presignGetObject`/`openObjectStream` để cho khách tải tài liệu và
// tải zip. Xem javadoc `R2Storage.openObjectStream` về ngoại lệ DUY NHẤT của bất biến "bytes never
// touch VPS" mà method đó mở ra.
@org.springframework.modulith.NamedInterface("storage")
package xyz.hustlytasker.review.storage;
