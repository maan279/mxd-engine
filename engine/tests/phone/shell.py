#!/usr/bin/env python3
"""Runs a command as root on the virtual phone. Usage: shell.py COMMAND"""
import socket, sys
s = socket.create_connection(("127.0.0.1", 2222), 60)
s.settimeout(600)
s.sendall((sys.argv[1] + "\nexit\n").encode())
while b := s.recv(65536): sys.stdout.write(b.decode(errors="replace")); sys.stdout.flush()
