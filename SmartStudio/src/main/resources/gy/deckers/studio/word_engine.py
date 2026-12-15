"""Private SmartStudio worker for the pinned Windows x64 LibreOfficeKit runtime."""
import ctypes as c
import json
import os
import pathlib
import sys
import threading
import zipfile
import xml.etree.ElementTree as ET
from ctypes import c_void_p as P, c_int as I, c_char_p as S, c_long as L

# Offsets by pointer slot in LibreOfficeKit.h (26.8), including nSize at zero.
DESTROY, SAVE, TYPE, PAGES = 1, 2, 3, 5
PAINT, MODE, SIZE, INIT, REGISTER, KEY, MOUSE, COMMAND = range(10, 18)
SELECTION, PASTE, VISIBLE = 19, 20, 25
root = pathlib.Path.cwd()
events = {}
lock = threading.Lock()
command_finished = threading.Event()


def call(obj, index, result, args=(), *values):
    table = c.cast(obj, c.POINTER(c.POINTER(P)))[0]
    if table[0] <= index * c.sizeof(P) or not table[index]:
        raise RuntimeError("Unsupported document engine version.")
    return c.CFUNCTYPE(result, P, *args)(table[index])(obj, *values)


@c.CFUNCTYPE(None, I, S, P)
def notify(kind, payload, unused):
    if kind == 16:
        command_finished.set()
    if kind in (0, 1, 2, 5, 6, 8, 13):
        value = payload.decode('utf-8', errors='replace') if payload else ''
        with lock:
            key = value.split('=', 1)[0] if kind == 8 else str(kind)
            if len(key) < 128 and len(events) < 256:
                events[key] = value


def send(response, data=b''):
    with lock:
        response['events'] = dict(events)
        events.clear()
    response['length'] = len(data)
    sys.stdout.buffer.write(json.dumps(response, ensure_ascii=True).encode() + b'\n')
    if data:
        sys.stdout.buffer.write(data)
    sys.stdout.buffer.flush()


def string_result(doc, slot, args=(), *values):
    ptr = call(doc, slot, P, args, *values)
    if not ptr:
        return ''
    try:
        return c.string_at(ptr).decode('utf-8', errors='replace')
    finally:
        # Use the same runtime that allocated the returned string.
        c.CDLL('ucrtbase.dll').free(P(ptr))


def writer_action(model, req):
    import uno
    view = model.CurrentController.ViewCursor
    action = req['op']
    if action in ('layout', 'applyLayout', 'header', 'footer'):
        style = model.StyleFamilies.getByName('PageStyles').getByName(view.PageStyleName)
        # DOCX columns can reopen as a Writer text section inside a single-column page.
        column_owner = view.TextSection or style
        fields = ('Width', 'Height', 'LeftMargin', 'RightMargin', 'TopMargin', 'BottomMargin')
        if action == 'layout':
            layout = {name: int(style.getPropertyValue(name)) for name in fields}
            layout['columns'] = max(1, column_owner.TextColumns.ColumnCount)
            return send(layout)
        if action == 'applyLayout':
            values = req['args']
            w, h, left, right, top, bottom = (int(values[name]) for name in fields)
            count = int(values['columns'])
            if not (2500 <= min(w, h) and max(w, h) <= 120000 and min(left, right, top, bottom) >= 0
                    and w-left-right >= 1000*count and h-top-bottom >= 1000 and 1 <= count <= 8):
                raise ValueError('Check paper size, margins and columns.')
            undo = model.UndoManager
            undo.enterUndoContext('Page setup')
            try:
                style.IsLandscape = w > h
                for name in fields:
                    style.setPropertyValue(name, int(values[name]))
                if count != max(1, column_owner.TextColumns.ColumnCount):
                    columns = column_owner.TextColumns
                    columns.setColumnCount(count)
                    column_owner.TextColumns = columns
            finally:
                undo.leaveUndoContext()
        else:
            prefix = action.title()
            style.setPropertyValue(prefix+'IsOn', True)
            text = style.getPropertyValue(prefix+'Text')
            view.gotoRange(text.End, False)
    elif action == 'section':
        section = model.createInstance('com.sun.star.text.TextSection')
        view.Text.insertTextContent(view, section, False)
    elif action == 'cell':
        cell = view.Cell
        if not view.TextTable or not cell:
            raise ValueError('Click inside the table cell to format.')
        if 'colour' in req:
            cell.BackColor = int(req['colour'])
        if 'border' in req:
            line = uno.createUnoStruct('com.sun.star.table.BorderLine')
            line.Color = int(req['border'])
            line.OuterLineWidth = int(req['weight'])
            for edge in ('LeftBorder', 'RightBorder', 'TopBorder', 'BottomBorder'):
                cell.setPropertyValue(edge, line)
    elif action == 'images':
        names = list(model.GraphicObjects.ElementNames)
        selection = model.CurrentSelection
        return send(dict(names=names, selected=getattr(selection, 'Name', '')))
    elif action in ('imageInfo', 'imageFormat'):
        selection = model.GraphicObjects.getByName(req['image'])
        crop = selection.GraphicCrop
        if action == 'imageInfo':
            return send(dict(width=selection.Width, height=selection.Height, left=crop.Left,
                             top=crop.Top, right=crop.Right, bottom=crop.Bottom))
        values = req['args']
        if min(values['width'], values['height']) <= 0:
            raise ValueError('Width and height must be positive.')
        crop.Left, crop.Top = values['left'], values['top']
        crop.Right, crop.Bottom = values['right'], values['bottom']
        selection.GraphicCrop = crop
        selection.Width = values['width']
        selection.Height = values['height']
    elif action == 'copyFormat':
        properties = ('CharWeight', 'CharPosture', 'CharUnderline', 'CharColor', 'CharHeight',
                      'CharFontName', 'CharStrikeout', 'CharBackColor')
        global copied_format
        copied_format = {name: view.getPropertyValue(name) for name in properties}
    elif action == 'applyFormat':
        if not globals().get('copied_format'):
            raise ValueError('Copy formatting from some text first.')
        for name, value in copied_format.items():
            if value is not None:
                view.setPropertyValue(name, value)
    elif action == 'replace':
        descriptor = model.createReplaceDescriptor()
        descriptor.SearchString = req['search']
        descriptor.ReplaceString = req['text']
        return send(dict(count=model.replaceAll(descriptor)))
    elif action == 'hyperlink':
        url = req['url']
        if not url.lower().startswith(('https://', 'http://', 'mailto:')):
            raise ValueError('Use a web or email address.')
        cursor = view.Text.createTextCursorByRange(view)
        if not cursor.String:
            cursor.String = req['text'] or url
        cursor.HyperLinkURL = url
        view.gotoRange(cursor.End, False)
    elif action == 'spell':
        ctx = uno.getComponentContext()
        manager = ctx.ServiceManager.createInstanceWithContext('com.sun.star.linguistic2.LinguServiceManager', ctx)
        checker = manager.getSpellChecker()
        locale = uno.createUnoStruct('com.sun.star.lang.Locale', 'en', 'US', '')
        if not checker.hasLocale(locale):
            raise ValueError('The English dictionary is missing.')
        word = view.Text.createTextCursorByRange(view)
        if word.isCollapsed():
            word.gotoStartOfWord(False)
            word.gotoEndOfWord(True)
        value = word.String.strip()
        if not value or len(value) > 100 or ' ' in value:
            raise ValueError('Select a single word to check.')
        result = uno.invoke(checker, 'spell', (value, 1033, uno.Any('[]com.sun.star.beans.PropertyValue', ())))
        if result:
            view.gotoRange(word.Start, False)
            view.gotoRange(word.End, True)
        return send(dict(word=value, valid=not result, suggestions=list(result.getAlternatives())[:12] if result else []))
    elif action == 'paragraph':
        values = req['args']
        view.ParaTopMargin = int(values['before'])
        view.ParaBottomMargin = int(values['after'])
        view.ParaFirstLineIndent = int(values['indent'])
        if values['tab']:
            stop = uno.createUnoStruct('com.sun.star.style.TabStop')
            stop.Position = int(values['tab'])
            view.ParaTabStops = (stop,)
    elif action == 'stats':
        return send(dict(words=model.WordCount, characters=model.CharacterCount))
    send({})


def on_writer_thread(model, req):
    # Apply multi-step format changes on Writer's event thread, so paint and
    # selection callbacks cannot interrupt a partially formatted table.
    import uno
    import unohelper
    from com.sun.star.awt import XCallback
    done = threading.Event()
    errors = []

    class Action(unohelper.Base, XCallback):
        def notify(self, unused):
            try:
                writer_action(model, req)
            except Exception as error:
                errors.append(error)
            finally:
                done.set()

    ctx = uno.getComponentContext()
    callback = ctx.ServiceManager.createInstanceWithContext('com.sun.star.awt.AsyncCallback', ctx)
    callback.addCallback(Action(), None)
    done.wait()
    if errors:
        raise errors[0]


def process(doc, req, toolkit, model):
    op = req['op']
    # Keyboard and mouse input are posted to the UI thread. Drain them before
    # inspecting selection or taking a snapshot, even on immediate Ctrl+S.
    if op not in ('key', 'mouse', 'poll', 'render', 'page'):
        toolkit.processEventsToIdle()
    if op in ('layout', 'applyLayout', 'header', 'footer', 'replace', 'hyperlink', 'spell', 'stats', 'paragraph',
              'cell', 'section', 'images', 'imageInfo', 'imageFormat', 'copyFormat', 'applyFormat'):
        return on_writer_thread(model, req)
    if op == 'page':
        width, height = L(), L()
        call(doc, SIZE, None, [P, P], c.byref(width), c.byref(height))
        return send(dict(width=width.value, height=height.value, pages=string_result(doc, PAGES)))
    if op == 'render':
        x, y, w, h, pw, ph = req['args']
        if min(w, h, pw, ph) <= 0 or pw * ph > 16777216:
            raise ValueError('Preview area too large.')
        pixels = c.create_string_buffer(pw * ph * 4)
        call(doc, VISIBLE, None, [I]*4, x, y, w, h)
        call(doc, PAINT, None, [P]+[I]*6, pixels, pw, ph, x, y, w, h)
        return send(dict(mode=call(doc, MODE, I)), pixels.raw)
    if op == 'key':
        for char, code in req['args']:
            for event in (0, 1):
                call(doc, KEY, None, [I]*3, event, char, code)
    elif op == 'mouse':
        call(doc, MOUSE, None, [I]*6, *req['args'])
    elif op == 'command':
        args = json.dumps(req.get('args', {})).encode()
        command_finished.clear()
        call(doc, COMMAND, None, [S, S, c.c_bool], ('.uno:'+req['name']).encode(), args, True)
        command_finished.wait(1)
    elif op == 'selection':
        return send(dict(text=string_result(doc, SELECTION, [S, P], b'text/plain;charset=utf-8', None)))
    elif op == 'copy':
        return send(dict(text=string_result(doc, SELECTION, [S, P], b'text/plain;charset=utf-8', None),
                         html=string_result(doc, SELECTION, [S, P], b'text/html', None)))
    elif op == 'paste':
        import base64
        data = base64.b64decode(req['data'])
        if not call(doc, PASTE, c.c_bool, [S, S, c.c_size_t], req['mime'].encode(), data, len(data)):
            raise ValueError('This content could not be pasted.')
    elif op in ('docx', 'pdf'):
        target = root / ('output.' + op)
        target.unlink(missing_ok=True)
        if not call(doc, SAVE, I, [S, S, S], target.as_uri().encode(), op.encode(), None):
            raise ValueError('Document export failed.')
        if target.stat().st_size > 128 * 1024 * 1024:
            raise ValueError('The exported document is too large.')
        data = target.read_bytes()
        target.unlink()
        return send({}, data)
    elif op != 'poll':
        raise ValueError('Unknown editor operation.')
    send({})


def check_source(source):
    if source.suffix == '.doc':
        with source.open('rb') as stream:
            if stream.read(8) != bytes.fromhex('d0cf11e0a1b11ae1'):
                raise ValueError('Choose a binary Word DOC file or a DOCX document.')
        return
    if not zipfile.is_zipfile(source):
        raise ValueError('This DOCX file is damaged or password protected.')
    with zipfile.ZipFile(source) as archive:
        parts = archive.infolist()
        if len(parts) > 5000 or sum(part.file_size for part in parts) > 192*1024*1024:
            raise ValueError('The expanded Word document is too large.')
        if 'word/document.xml' not in archive.namelist():
            raise ValueError('Choose a Word document.')
        names = set()
        for part in parts:
            path = part.filename.lower()
            if path in names or path.startswith('/') or '..' in path.split('/') or '\\' in path:
                raise ValueError('Invalid Word document archive.')
            names.add(path)
            if 'vbaproject' in path or 'activex/' in path or 'embeddings/' in path:
                raise ValueError('Remove macros and embedded objects from a separate copy before importing.')
            if path.endswith('.rels'):
                for link in ET.fromstring(archive.read(part)):
                    if link.get('TargetMode', '').lower() == 'external' and not link.get('Type', '').endswith('/hyperlink'):
                        raise ValueError('Embed linked files before opening this document.')


def main():
    program = pathlib.Path(os.environ['UNO_PATH'])
    dll_directory = os.add_dll_directory(str(program))
    font_errors = 0
    if (root/'fonts.json').exists():
        import hashlib
        for filename in json.loads((root/'fonts.json').read_text(encoding='utf-8')):
            font = pathlib.Path(filename)
            try:
                if hashlib.sha256(font.read_bytes()).hexdigest() != font.stem:
                    raise ValueError('Font changed.')
                # FR_PRIVATE registers only in this document process.
                if not c.windll.gdi32.AddFontResourceExW(str(font), 0x10, None):
                    font_errors += 1
            except (ValueError, OSError):
                font_errors += 1
    os.environ.update(SAL_DISABLESKIA='1', SAL_DISABLE_PRINTERLIST='1', SAL_DISABLE_DEFAULTPRINTER='1',
                      SAL_DISABLE_OPENCL='1', LOK_HOST_ALLOWLIST='(?!)')
    dll = c.CDLL(str(program/'mergedlo.dll'))
    hook = dll.libreofficekit_hook_2
    hook.argtypes = [S, S]
    hook.restype = P
    office = hook(str(program).encode(), (root/'profile').as_uri().encode())
    if not office:
        raise RuntimeError('Could not start the document engine.')
    doc = None
    try:
        source = next(root.glob('input.doc*'), None)
        if source:
            check_source(source)
        url = source.as_uri() if source else 'private:factory/swriter'
        doc = call(office, 4, P, [S, S], url.encode(), b'MacroSecurityLevel=3,EnableMacrosExecution=false')
        if not doc or call(doc, TYPE, I) != 0:
            raise ValueError('Cannot open this Word file. Check its format and password protection.')
        call(doc, INIT, None, [S], b'{}')
        call(doc, REGISTER, None, [P, P], notify, None)
        # On Windows the hidden Writer frame gets keyboard events but does not
        # automatically become the target of toolbar commands.
        import uno
        ctx = uno.getComponentContext()
        desktop = ctx.ServiceManager.createInstanceWithContext("com.sun.star.frame.Desktop", ctx)
        desktop.setActiveFrame(desktop.Frames.getByIndex(0))
        toolkit = ctx.ServiceManager.createInstanceWithContext("com.sun.star.awt.Toolkit", ctx)
        model = desktop.Frames.getByIndex(0).Controller.Model
        if font_errors:
            with lock:
                events['fontErrors'] = font_errors
        process(doc, {'op':'page'}, toolkit, model)
        for line in sys.stdin.buffer:
            req = json.loads(line)
            if req['op'] == 'close':
                model.setModified(False)
                break
            try:
                process(doc, req, toolkit, model)
            except Exception as error:
                send(dict(error=str(error)))
    finally:
        if doc:
            call(doc, DESTROY, None)
        call(office, DESTROY, None)


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        send(dict(error=str(error)))
