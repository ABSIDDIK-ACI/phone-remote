# Makes a small copy of the Windows notification database for the tests: python3 notes_db.py <file>
import sqlite3, sys, os, time
f=sys.argv[1]
if os.path.exists(f): os.remove(f)
d=sqlite3.connect(f); d.execute('PRAGMA journal_mode=WAL')
d.execute('CREATE TABLE NotificationHandler(RecordId INTEGER PRIMARY KEY, PrimaryId TEXT NOT NULL COLLATE NOCASE, WNSId TEXT, HandlerType TEXT, WNFEventName INT64, SystemDataPropertySet BLOB, CreatedTime DATETIME, ModifiedTime DATETIME, ParentId TEXT, ContainerSid TEXT)')
d.execute('CREATE TABLE Notification("Order" INTEGER PRIMARY KEY, Id INTEGER UNIQUE, HandlerId INTEGER, ActivityId GUID, Type TEXT NOT NULL, Payload BLOB, Tag TEXT, "Group" TEXT, ExpiryTime INT64, ArrivalTime INT64, DataVersion INT64 DEFAULT 0, PayloadType TEXT NOT NULL, BootId INT64 DEFAULT 0, ExpiresOnReboot BOOLEAN DEFAULT FALSE)')
d.executemany('INSERT INTO NotificationHandler(RecordId,PrimaryId) VALUES(?,?)',[(1,'MSTeams_8wekyb3d8bbwe!MSTeams'),(2,'{6D809377-6AF0-444B-8957-A3773F02200E}\\Phone Remote\\PhoneRemote.exe')])
x=lambda a,b:f'<toast><visual><binding template="ToastGeneric"><text>{a}</text><text>{b}</text></binding></visual></toast>'.encode()
for o,h,ty,p in [(1,1,'toast',x('Old','x')),(2,1,'toast',x('Rahim','আসছি')),(3,1,'tile',x('Tile','x')),(4,2,'toast',x('Own','x')),(5,9,'toast',x('Later','y'))]:
    d.execute('INSERT INTO Notification("Order",Id,HandlerId,Type,Payload,ArrivalTime,PayloadType) VALUES(?,?,?,?,?,?,?)',(o,o+100,h,ty,p,int(1798700000*10**7)+116444736000000000,'Xml'))
d.commit(); d.close()
