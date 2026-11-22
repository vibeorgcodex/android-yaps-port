// Copy whole encoded samples so that the microphone and screen recording keep their original quality.
export async function splitRecording(media, file, onPart, onStatus, limit = 30 * 1024 ** 2, seconds = 120) {
    const input = new media.Input({ formats: [media.MP4, media.QTFF], source: new media.BlobSource(file) });
    try {
        const video = await input.getPrimaryVideoTrack();
        if (!video) throw Error('В файле нет видеодорожки.');
        const streams = await Promise.all([video, ...await input.getAudioTracks()].map(async track => ({
            track, sink: new media.EncodedPacketSink(track), codec: await track.getCodec(),
            config: await track.getDecoderConfig()
        })));
        if (streams.some(s => !s.codec || !s.config)) throw Error('Этот формат дорожки не поддерживается.');
        const meta = {metadataOnly: true};
        const groups = [];
        let count = 0;
        for await (const packet of streams[0].sink.packets(undefined, undefined, meta)) {
            if (packet.type === 'key') groups.push({ start: packet.timestamp, bytes: 0 });
            if (!groups.length) throw Error('Видеодорожка начинается с неполного ключевого кадра.');
            groups.at(-1).bytes += packet.byteLength + 32;
            count++;
        }
        if (!count) throw Error('Видеодорожка пуста.');
        for (const stream of streams.slice(1)) {
            let index = 0;
            for await (const packet of stream.sink.packets(undefined, undefined, meta)) {
                while (index + 1 < groups.length && packet.timestamp >= groups[index + 1].start) index++;
                groups[index].bytes += packet.byteLength + 32;
            }
        }
        const duration = await input.computeDuration();
        const ranges = [];
        for (let i = 0; i < groups.length;) {
            const start = i;
            let bytes = groups[i++].bytes;
            while (i < groups.length && bytes + groups[i].bytes <= limit * .97 &&
                    groups[i].start - groups[start].start < seconds) bytes += groups[i++].bytes;
            if (bytes >= limit) throw Error('Один интервал между ключевыми кадрами слишком велик для нарезки без перекодирования.');
            ranges.push({start: groups[start].start, end: i < groups.length ? groups[i].start : Infinity});
        }
        const rotation = await video.getRotation();
        const iterators = streams.map(s => s.sink.packets());
        const heads = await Promise.all(iterators.map(async it => (await it.next()).value));
        for (const [index, range] of ranges.entries()) {
            onStatus(index + 1, ranges.length);
            const output = new media.Output({format: new media.Mp4OutputFormat(), target: new media.BufferTarget()});
            const sources = streams.map((s, j) => {
                const source = j === 0 ? new media.EncodedVideoPacketSource(s.codec) : new media.EncodedAudioPacketSource(s.codec);
                if (j === 0) output.addVideoTrack(source, {rotation});
                else output.addAudioTrack(source);
                return source;
            });
            await output.start();
            const origin = index === 0 ? Math.min(range.start, ...heads.filter(Boolean).map(p => p.timestamp)) : range.start;
            await Promise.all(streams.map(async (stream, j) => {
                let first = true;
                while (heads[j]) {
                    const p = heads[j];
                    if (j === 0 ? (!first && p.type === 'key' && p.timestamp >= range.end) : p.timestamp >= range.end) break;
                    await sources[j].add(p.clone({timestamp: p.timestamp - origin}), first ? {decoderConfig: stream.config} : undefined);
                    first = false;
                    heads[j] = (await iterators[j].next()).value;
                }
                sources[j].close();
            }));
            await output.finalize();
            const blob = new Blob([output.target.buffer], {type: 'video/mp4'});
            if (blob.size > limit) throw Error('Фрагмент превысил допустимый размер.');
            await onPart(blob, index + 1, Math.max(0, origin), Math.min(range.end, duration));
        }
    } finally {
        input.dispose();
    }
}
