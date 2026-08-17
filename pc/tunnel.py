# -*- coding: utf-8 -*-
"""
Codex Remote 公网隧道（PC 端）
- 通过 SSH 反向隧道把本机 app-server 暴露到公网服务器
- 自动确保服务器端中继(relay)与防火墙就绪（幂等，不碰其它项目）
- 断线自动重连
"""
import paramiko, socket, threading, time, json, os, sys, io

CONFIG_PATH = os.path.join(os.path.expanduser('~'), '.codex', 'remote', 'server-config.json')
LOG_PATH = os.path.join(os.path.expanduser('~'), '.codex', 'remote', 'tunnel.log')

RELAY_PATH = '/opt/codex-remote-relay/relay.py'
RELAY_DIR = '/opt/codex-remote-relay'

RELAY_CODE = r'''#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# Codex Remote 公网中继: 0.0.0.0:PORT -> 127.0.0.1:TUNNEL_PORT
import socket, threading, sys, os
PUB = ('0.0.0.0', int(os.environ.get('RELAY_PORT', '8765')))
BACK = ('127.0.0.1', int(os.environ.get('TUNNEL_PORT', '18765')))
def pipe(a, b):
    try:
        while True:
            d = a.recv(65536)
            if not d: break
            b.sendall(d)
    except Exception:
        pass
    finally:
        try: a.close()
        except Exception: pass
        try: b.close()
        except Exception: pass
def handle(conn):
    try:
        up = socket.create_connection(BACK, timeout=10)
    except Exception:
        conn.close(); return
    threading.Thread(target=pipe, args=(conn, up), daemon=True).start()
    threading.Thread(target=pipe, args=(up, conn), daemon=True).start()
def main():
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(PUB); s.listen(64)
    print('relay %s:%s -> %s:%s' % (PUB[0], PUB[1], BACK[0], BACK[1])); sys.stdout.flush()
    while True:
        c, _ = s.accept()
        threading.Thread(target=handle, args=(c,), daemon=True).start()
if __name__ == '__main__':
    main()
'''

def log(msg):
    line = time.strftime('%Y-%m-%d %H:%M:%S') + ' ' + msg
    print(line, flush=True)  # stdout 重定向到 tunnel.log

def load_config():
    with open(CONFIG_PATH, 'r', encoding='utf-8') as f:
        return json.load(f)

def ssh_connect(cfg):
    c = paramiko.SSHClient()
    c.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    c.connect(cfg['host'], port=cfg.get('ssh_port', 22), username=cfg['user'],
              password=cfg['password'], timeout=20, banner_timeout=20, auth_timeout=20)
    return c

def ssh_run(c, cmd, t=25):
    _, so, se = c.exec_command(cmd, timeout=t)
    return (so.read().decode('utf-8', 'replace') + se.read().decode('utf-8', 'replace')).strip()

def ensure_relay(cfg):
    """确保服务器端中继 + 防火墙就绪（幂等）"""
    relay_port = cfg['relay_port']
    tunnel_port = cfg['tunnel_port']
    c = ssh_connect(cfg)
    try:
        # 1) 中继脚本
        if ssh_run(c, 'test -f %s && echo yes || echo no' % RELAY_PATH) != 'yes':
            ssh_run(c, 'mkdir -p %s' % RELAY_DIR)
            sftp = c.open_sftp()
            with sftp.open(RELAY_PATH, 'w') as f:
                f.write(RELAY_CODE)
            sftp.close()
            log('relay script deployed')
        # 2) 若未监听则启动
        listening = ssh_run(c, "ss -tln | grep -q ':%s ' && echo yes || echo no" % relay_port)
        if listening != 'yes':
            cmd = "RELAY_PORT=%d TUNNEL_PORT=%d nohup /usr/local/bin/python3.9 %s > %s/relay.log 2>&1 & echo started" % (relay_port, tunnel_port, RELAY_PATH, RELAY_DIR)
            ssh_run(c, cmd)
            time.sleep(2)
            log('relay started (port %s)' % relay_port)
        # 3) 防火墙
        fw = ssh_run(c, "firewall-cmd --list-ports 2>/dev/null | grep -q '%d/tcp' && echo yes || echo no" % relay_port)
        if fw != 'yes':
            ssh_run(c, 'firewall-cmd --permanent --add-port=%d/tcp >/dev/null 2>&1; firewall-cmd --reload >/dev/null 2>&1' % relay_port)
            log('firewall opened %s/tcp' % relay_port)
    finally:
        c.close()

def pipe(a, b):
    try:
        while True:
            d = a.recv(65536)
            if not d:
                break
            b.sendall(d)
    except Exception:
        pass
    finally:
        try: a.close()
        except Exception: pass
        try: b.close()
        except Exception: pass

def handle(chan, local_port):
    try:
        local = socket.create_connection(('127.0.0.1', local_port), timeout=10)
    except Exception:
        try: chan.close()
        except Exception: pass
        return
    threading.Thread(target=pipe, args=(chan, local), daemon=True).start()
    threading.Thread(target=pipe, args=(local, chan), daemon=True).start()

def run_tunnel(cfg):
    while True:
        try:
            c = ssh_connect(cfg)
            t = c.get_transport()
            t.set_keepalive(30)
            t.request_port_forward('127.0.0.1', cfg['tunnel_port'])
            log('tunnel up: server:%s -> local:%s' % (cfg['tunnel_port'], cfg['local_port']))
            while True:
                chan = t.accept(2)
                if chan is not None:
                    threading.Thread(target=handle, args=(chan, cfg['local_port']), daemon=True).start()
        except Exception as e:
            log('tunnel error: %s (retry in 5s)' % e)
            time.sleep(5)

def main():
    cfg = load_config()
    log('starting codex remote tunnel -> %s:%s' % (cfg['host'], cfg['relay_port']))
    ensure_relay(cfg)
    run_tunnel(cfg)

if __name__ == '__main__':
    main()