"""Prepare MP3 copies from a curated import group without changing source files."""
import argparse
import concurrent.futures
import hashlib
import json
from pathlib import Path

parser=argparse.ArgumentParser()
parser.add_argument('--root',required=True)
parser.add_argument('--manifest',required=True)
parser.add_argument('--output-root',required=True)
parser.add_argument('--output-manifest',required=True)
parser.add_argument('--group',required=True)
parser.add_argument('--workers',type=int,default=2)
parser.add_argument('--bitrate',type=int,choices=(256,320),default=256,help='MP3 bitrate in kbps (default: 256)')
args=parser.parse_args()
import av
import mutagen

root=Path(args.root).resolve(strict=True)
output=Path(args.output_root).resolve()
output.mkdir(parents=True,exist_ok=True)
manifest=json.loads(Path(args.manifest).read_text(encoding='utf-8'))
rows=[row for row in manifest['tracks'] if row['group']==args.group and not row.get('metadata_only')]


def transcode(row):
    source=(root/row['source']).resolve(strict=True)
    if not source.is_relative_to(root):raise ValueError('Source outside root')
    relative=Path(args.group+'-mp3')/Path(row['source']).relative_to(Path(row['source']).parts[0]).with_suffix('.mp3')
    destination=output/relative
    if destination.resolve()==source or not destination.resolve().is_relative_to(output):
        raise ValueError('Output must stay inside its own directory and differ from the source')
    destination.parent.mkdir(parents=True,exist_ok=True)
    with source.open('rb') as stream:original_hash=hashlib.file_digest(stream,'sha256').hexdigest()
    if original_hash!=row['sha256']:raise ValueError('Source has changed: '+source.name)
    temp=destination.with_suffix('.partial.mp3')
    with av.open(str(source)) as incoming, av.open(str(temp),'w',format='mp3') as outgoing:
        outgoing.metadata.update({'title':row['title'],'artist':row['artist'],'album':row['album'],'genre':row['genre'],
                                  'date':str(row.get('release_year') or ''),'track':str(row.get('track_number') or '')})
        encoded=outgoing.add_stream('libmp3lame',rate=48000)
        encoded.bit_rate=args.bitrate*1000
        encoded.layout='stereo'
        encoded.codec_context.format='fltp'
        encoded.codec_context.thread_count=1
        resampler=av.AudioResampler(format='fltp',layout='stereo',rate=48000,threads=1)
        for frame in incoming.decode(audio=0):
            for sampled in resampler.resample(frame):
                sampled.pts=None
                for packet in encoded.encode(sampled):outgoing.mux(packet)
        for sampled in resampler.resample(None):
            sampled.pts=None
            for packet in encoded.encode(sampled):outgoing.mux(packet)
        for packet in encoded.encode(None):outgoing.mux(packet)
    audio=mutagen.File(temp,easy=True)
    if not audio or abs(audio.info.length-row['duration'])>1 or audio.info.sample_rate!=48000 or audio.info.channels!=2 or abs(audio.info.bitrate-args.bitrate*1000)>1000:
        raise ValueError('Converted audio validation failed: '+source.name)
    temp.replace(destination)
    with destination.open('rb') as stream:digest=hashlib.file_digest(stream,'sha256').hexdigest()
    return {**row,'source':relative.as_posix(),'source_sha256':original_hash,'encoding':f'MP3 {args.bitrate} kbps, 48 kHz, stereo',
            'sha256':digest,'size':destination.stat().st_size,'duration':float(audio.info.length)}


converted=[]
with concurrent.futures.ThreadPoolExecutor(max_workers=max(1,min(args.workers,4))) as pool:
    futures=[pool.submit(transcode,row) for row in rows]
    for future in concurrent.futures.as_completed(futures):
        row=future.result();converted.append(row)
        print(f'Converted {len(converted)}/{len(rows)}: {row["title"]}',flush=True)
lookup={(row['artist'],row['album'],row['title'],row.get('track_number')):row for row in converted}
manifest['tracks']=[lookup[(row['artist'],row['album'],row['title'],row.get('track_number'))] if row['group']==args.group and not row.get('metadata_only') else row for row in manifest['tracks']]
Path(args.output_manifest).write_text(json.dumps(manifest,ensure_ascii=False,indent=2),encoding='utf-8')
print(f'Complete: {len(converted)} MP3 files, {sum(row["size"] for row in converted)/1e6:.1f} MB',flush=True)
