"""Build the partner list with twelve confirmed mappings and low battery reserved."""
from pathlib import Path
import argparse
import json

from docx import Document
from docx.enum.table import WD_CELL_VERTICAL_ALIGNMENT, WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Inches, Pt, RGBColor


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
DEFAULT_OUT = ROOT / 'output' / '福大四项告警核查-20261209'
DISPLAY_NAMES = {
    'SOS': 'SOS 紧急求助',
    'HELMET_REMOVED': '脱帽报警',
    'AREA_EXIT': '离开工作区域',
    'RESTRICTED_AREA_ENTRY': '进入禁区',
    'TEMPERATURE_HIGH': '设备／环境高温',
    'FALL_OR_IMPACT': '跌落或撞击',
    'IMMOBILITY': '静默／长时间静止',
    'ELECTRIC_PROXIMITY': '近电报警',
    'HEIGHT_EXCEEDED': '登高报警',
    'BOTH_HOOKS_DETACHED': '双钩未挂接',
    'SINGLE_HOOK_DETACHED': '单钩未挂接',
    'LOW_ANCHOR': '高作低挂',
}
PENDING_NAMES = {
    'LOW_BATTERY': '低电量报警',
}


def build(output_dir: Path) -> Path:
    mapping = json.loads((HERE / 'alarm-mapping.json').read_text(encoding='utf-8'))
    contract = json.loads((HERE / 'openapi.json').read_text(encoding='utf-8'))
    enum_values = set(contract['components']['schemas']['AlarmItem']['properties']['alarmType']['enum'])
    mapped = {row['alarmType'] for row in mapping['mappings']}
    raw_codes = {row['rawAlarmType'] for row in mapping['mappings']}
    reserved = set(mapping['reservedAlarmTypes'])
    assert raw_codes == {'1', '2', '3', '4', '5', '6', '7', '11', '12', '27', '44', '46'}
    assert len(mapping['mappings']) == len(raw_codes)
    assert mapped == set(DISPLAY_NAMES), 'Concise list must match the confirmed mapping'
    assert mapped.isdisjoint(reserved)
    assert mapped | reserved | {'UNKNOWN'} == enum_values
    assert contract['info']['version'] == mapping['revision']
    pending = set(PENDING_NAMES)
    assert pending <= reserved and pending.isdisjoint(mapped)
    rows = [(name, kind) for kind, name in DISPLAY_NAMES.items()]
    rows += [(name, kind) for kind, name in PENDING_NAMES.items()] + [('未知告警', 'UNKNOWN')]
    assert len(mapped) == 12 and len(pending) == 1 and len(rows) == 14

    doc = Document()
    section = doc.sections[0]
    section.page_width, section.page_height = Inches(8.5), Inches(11)
    section.left_margin = section.right_margin = Inches(1)
    section.top_margin = section.bottom_margin = Inches(1)
    section.header_distance = section.footer_distance = Inches(.45)
    for name in ['Normal', 'Title', 'Header', 'Footer']:
        style = doc.styles[name]
        style.font.name = 'Times New Roman'
        style.font.color.rgb = RGBColor(0, 0, 0)
        fonts = style.element.get_or_add_rPr().get_or_add_rFonts()
        fonts.set(qn('w:eastAsia'), '宋体')
        for attribute in ['asciiTheme', 'hAnsiTheme', 'eastAsiaTheme', 'cstheme']:
            fonts.attrib.pop(qn('w:' + attribute), None)
    normal = doc.styles['Normal']
    normal.font.size = Pt(12)
    normal.paragraph_format.line_spacing = 1.1
    normal.paragraph_format.space_after = Pt(6)
    title = doc.styles['Title']
    title.font.size = Pt(18)
    title.paragraph_format.space_after = Pt(8)
    title.paragraph_format.keep_with_next = True
    for border in title.element.xpath('./w:pPr/w:pBdr/w:bottom'):
        border.set(qn('w:val'), 'nil')

    def para(text, size=10.5, before=0, after=6):
        paragraph = doc.add_paragraph()
        paragraph.paragraph_format.space_before = Pt(before)
        paragraph.paragraph_format.space_after = Pt(after)
        paragraph.add_run(text).font.size = Pt(size)
        return paragraph

    header = section.header.paragraphs[0]
    header.text = '智能穿戴平台　福大接口对接资料'
    header.runs[0].font.size = Pt(9)
    footer = section.footer.paragraphs[0]
    footer.alignment = WD_ALIGN_PARAGRAPH.CENTER
    footer.add_run('第 ').font.size = Pt(9)
    page = OxmlElement('w:fldSimple')
    page.set(qn('w:instr'), 'PAGE')
    footer._p.append(page)
    footer.add_run(' 页').font.size = Pt(9)

    doc.add_paragraph('告警类型与枚举说明', 'Title')
    para('V' + mapping['revision'] + '　　2026 年 12 月 9 日')
    para('适用范围：本期安全帽、安全带对接。alarmType 为区分大小写的字符串。', 11)

    table = doc.add_table(rows=1, cols=2)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    table.autofit = False
    widths = [2.65, 3.85]
    for column, width in zip(table.columns, widths):
        column.width = Inches(width)
    borders = OxmlElement('w:tblBorders')
    for edge in ['top', 'left', 'bottom', 'right', 'insideH', 'insideV']:
        border = OxmlElement('w:' + edge)
        for key, value in [('val', 'single'), ('sz', '4'), ('color', 'D9D9D9')]:
            border.set(qn('w:' + key), value)
        borders.append(border)
    table._tbl.tblPr.append(borders)
    margins = OxmlElement('w:tblCellMar')
    for edge, value in [('top', 85), ('bottom', 85), ('left', 85), ('right', 85)]:
        margin = OxmlElement('w:' + edge)
        margin.set(qn('w:w'), str(value))
        margin.set(qn('w:type'), 'dxa')
        margins.append(margin)
    table._tbl.tblPr.append(margins)
    for index, values in enumerate([('中文名称', '枚举值（alarmType）')] + rows):
        row = table.rows[0] if index == 0 else table.add_row()
        properties = row._tr.get_or_add_trPr()
        properties.append(OxmlElement('w:cantSplit'))
        if index == 0:
            properties.append(OxmlElement('w:tblHeader'))
        for cell, value, width in zip(row.cells, values, widths):
            cell.width = Inches(width)
            cell.vertical_alignment = WD_CELL_VERTICAL_ALIGNMENT.CENTER
            paragraph = cell.paragraphs[0]
            paragraph.paragraph_format.space_after = Pt(0)
            paragraph.paragraph_format.line_spacing = 1.05
            if index == 0:
                paragraph.paragraph_format.keep_with_next = True
                shade = OxmlElement('w:shd')
                shade.set(qn('w:fill'), 'EDEFF2')
                cell._tc.get_or_add_tcPr().append(shade)
            run = paragraph.add_run(value)
            run.font.size = Pt(12)
            run.bold = index == 0

    interpretation_note = '告警类型以接口实际返回的 alarmType 为准，原始告警码见 rawAlarmType。'
    para(interpretation_note, before=8)

    doc.core_properties.title = '福大告警类型与枚举说明 V' + mapping['revision']
    doc.core_properties.subject = '安全帽、安全带本期对接告警枚举'
    doc.core_properties.author = '智能穿戴平台'
    doc.core_properties.keywords = '福大,alarmType,rawAlarmType,V' + mapping['revision']
    doc.core_properties.comments = ''
    output_dir.mkdir(parents=True, exist_ok=True)
    target = output_dir / ('福大-告警类型与枚举说明-V' + mapping['revision'] + '-20261209.docx')
    doc.save(target)

    reopened = Document(target)
    assert len(reopened.tables) == 1 and len(reopened.tables[0].rows) == len(rows) + 1
    assert len(reopened.tables[0].columns) == 2
    saved_rows = [(row.cells[0].text, row.cells[1].text) for row in reopened.tables[0].rows[1:]]
    assert saved_rows == rows
    assert {row[1] for row in saved_rows} & reserved == pending
    body = '\n'.join(p.text for p in reopened.paragraphs)
    body += '\n' + '\n'.join(cell.text for row in reopened.tables[0].rows for cell in row.cells)
    assert all(value not in body for value in ('选配', '蓝牙信标', '体温', '心率', '血压', '启用', '发布', '上线', '已部署', '实机已通过'))
    assert interpretation_note in body
    assert '单钩未挂超时' not in body and '15秒' not in body
    qa = output_dir / 'qa'
    qa.mkdir(exist_ok=True)
    (qa / 'content-check.json').write_text(json.dumps({
        'revision': mapping['revision'], 'rows': rows, 'columns': 2,
        'confirmedMappings': len(mapped), 'pendingMappings': len(pending), 'fallbackRows': 1,
        'enumValidation': 'passed', 'optionalLabelsRemoved': True,
        'implementationStatusOmitted': True,
        'actualResponseInterpretationIncluded': True,
    }, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    return target


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--output-dir', type=Path, default=DEFAULT_OUT)
    arguments = parser.parse_args()
    print(build(arguments.output_dir).resolve())
