@echo off
rem Asks for administrator rights and starts install.ps1 -Remove
powershell -NoProfile -Command "Start-Process powershell -Verb RunAs -ArgumentList '-NoProfile -NoExit -ExecutionPolicy Bypass -File \"%~dp0install.ps1\" -Remove'"
