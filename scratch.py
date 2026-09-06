import re

with open('diagram-explorer.html', 'r', encoding='utf-8') as f:
    content = f.read()

matches = re.findall(r'<svg.*?</svg>', content, flags=re.DOTALL | re.IGNORECASE)
p1_svgs = [m for m in matches if 'Availability' in m or 'availability' in m]

for i, m in enumerate(p1_svgs):
    # Look for title or desc
    desc = re.search(r'<desc>(.*?)</desc>', m, flags=re.DOTALL | re.IGNORECASE)
    print(f'--- SVG {i} DESC ---')
    if desc:
        print(desc.group(1).strip())
    else:
        print("No desc found.")
