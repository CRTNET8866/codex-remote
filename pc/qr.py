import qrcode, sys, os
sys.stdout.reconfigure(encoding='utf-8')
qr = qrcode.QRCode(border=4, box_size=12)
qr.add_data(sys.argv[1])
qr.make(fit=True)
qr.print_ascii(invert=False)
try:
    img = qr.make_image(fill_color='black', back_color='white')
    out = os.path.join(os.path.expanduser('~'), '.codex', 'remote', 'qrcode.png')
    img.save(out)
    print('PNG:' + out)
except Exception:
    pass
