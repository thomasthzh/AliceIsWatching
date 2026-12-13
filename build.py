"""Reproducible build route: JDK 17 + Android SDK platform/build-tools 35 + Go 1.25+."""
from pathlib import Path
from subprocess import run
import zipfile, sys, secrets, os, tempfile, shutil
src=Path(__file__).resolve().parent
def conf(name,default):return Path(os.getenv(name,str(default))).resolve()
dest=conf('PRISM_OUT',src/'dist')
dest.mkdir(exist_ok=True,parents=True)
jdk=conf('JAVA_HOME','.')/'bin'
sdk=conf('ANDROID_HOME','.')
jar=conf('PRISM_ANDROID_JAR',sdk/'platforms'/'android-35'/'android.jar')
tools=conf('PRISM_BUILD_TOOLS',sdk/'build-tools'/'35.0.0')
local=conf('PRISM_LOCAL',src/'.prism-build')
local.mkdir(exist_ok=True,parents=True)
tmp=Path(tempfile.mkdtemp(prefix='run-',dir=local))
android=src/'android'
def execute(*args,cwd=tmp):
    run(list(map(str,args)),cwd=cwd,check=True)
def java(*args):
    execute(jdk/'java.exe','-Duser.language=en',*args)
execute('go','test','-count=1','-v','.',cwd=src/'host')
# Keep generated COFF resources out of the source tree.
win=tmp/'host'
win.mkdir()
for source in (src/'host').iterdir():
    if source.is_file() and source.suffix in ('.go','.mod','.sum','.ps1'):
        shutil.copyfile(source,win/source.name)
execute('go','run','github.com/akavel/rsrc@v0.10.2','-arch','amd64','-ico',src/'art/AliceIsWatching.ico','-o',win/'alice_windows_amd64.syso')
execute('go','build','-buildvcs=false','-trimpath','-ldflags','-s -w','-o',dest/'AliceIsWatchingHost.exe','.',cwd=win)
classes=tmp/'classes'
classes.mkdir()
execute(jdk/'javac.exe','-J-Duser.language=en','-encoding','UTF-8','-source','8','-target','8','-bootclasspath',str(tools/'core-lambda-stubs.jar')+os.pathsep+str(jar),'-d',classes,*sorted((android/'src').glob('*.java')))
execute(tools/'aapt2.exe','compile','--dir',android/'res','-o',tmp/'res.zip')
execute(tools/'aapt2.exe','link','-I',jar,'-A',android/'assets','--manifest',android/'AndroidManifest.xml','-o',tmp/'base.apk',tmp/'res.zip')
with zipfile.ZipFile(tmp/'classes.jar','w') as z:
    for f in classes.rglob('*.class'):z.write(f,f.relative_to(classes))
java('-cp',tools/'lib'/'d8.jar','com.android.tools.r8.D8','--min-api','26','--lib',jar,'--release','--output',tmp,tmp/'classes.jar')
with zipfile.ZipFile(tmp/'base.apk','a',compression=zipfile.ZIP_DEFLATED) as z:z.write(tmp/'classes.dex','classes.dex')
execute(tools/'zipalign.exe','-f','4','base.apk','aligned.apk')
store=local/'prism.p12'
secret=local/'signing.pass'
if not store.exists():
    if not secret.exists():secret.write_text(secrets.token_urlsafe(35),encoding='ascii')
    execute(jdk/'keytool.exe','-J-Duser.language=en','-genkeypair','-alias','prism','-keystore',store,'-storetype','PKCS12','-storepass:file',secret,'-dname','CN=Prism Personal Build','-keyalg','RSA','-keysize','3072','-validity','10000')
sign=tools/'lib'/'apksigner.jar'
apk=dest/'AliceIsWatching.apk'
java('-jar',sign,'sign','--v4-signing-enabled','false','--ks',store,'--ks-pass','file:'+str(secret),'--out',apk,'aligned.apk')
java('-jar',sign,'verify','--verbose','--print-certs',apk)
execute(tools/'zipalign.exe','-c','4',apk)
print('Verified',apk)
