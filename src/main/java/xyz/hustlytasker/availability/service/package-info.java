// Named interface để `task` khai được cạnh `availability::service` (P1 Giai đoạn E). Không có file
// này thì `AvailabilityCheckerService` nằm trong phần nội bộ của module và mọi khai báo trỏ tới nó
// đều đỏ với "No named interface named 'service' found" — đúng lỗi mà `common::config` đã gây ra.
@org.springframework.modulith.NamedInterface("service")
package xyz.hustlytasker.availability.service;
