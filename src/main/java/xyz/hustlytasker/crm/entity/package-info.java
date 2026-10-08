// BG5 (2026-09-15) — NamedInterface THỨ HAI của module `crm` (sau `crm::repository`, P4 E). Mở vì `payroll` (xuất XLSX
// backup task theo tháng) cần đọc `Project.name` cho cột "Project" của hệ cũ; `crm::repository` đã mở từ P4 nhưng kiểu trả về
// (`Project`) chưa được mở nên `ModulithTest` đỏ ("No named interface named 'entity'"). Chỉ đọc — `crm` vẫn là writer duy nhất.
@org.springframework.modulith.NamedInterface("entity")
package xyz.hustlytasker.crm.entity;
