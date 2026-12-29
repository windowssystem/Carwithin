    #[test]
    fn qiyuan_startup_emits_placeholder_without_any_live_source() {
        let test = Output::with_hevc_mode(ClinkHevcMode::Off);
        let (peers, _) = test.connect();
        let placeholder = BundledPlaceholderVideo::new().unwrap();
        assert_eq!((placeholder.format().width, placeholder.format().height, placeholder.fps()), (1280,640,30));
        assert_eq!(placeholder.frames().len(),30);
        assert_transport_codec(&peers[&ClinkPorts::default().rtp],VideoCodec::H264);
        assert!(test.stats(|s| s.placeholder_frames > 0).live_frames == 0);
        assert!(test.probe.errors.lock().unwrap().is_empty());
        test.close();
    }

    #[test]
    fn qiyuan_startup_switches_from_placeholder_to_live_and_reconnects() {
        let bytes = include_bytes!("../../../kotlin/clink/src/main/resources/qiyuan-live-1280x640.h264");
        let units = nal::units(bytes,nal::Format::AnnexB).unwrap();
        let sps = units.iter().find(|n| n[0]&31 == 7).unwrap();
        let pps = units.iter().find(|n| n[0]&31 == 8).unwrap();
        let format = Arc::new(VideoFormat::create(0,VideoCodec::H264,
            AvcConfig::from_parameter_sets(sps,pps).unwrap().into(),Some(30.0)).unwrap());
        let mut picture = Vec::new();
        for unit in units {
            if unit[0]&31 == 9 && !picture.is_empty() { break; }
            if [1,5,6].contains(&(unit[0]&31)) {
                picture.extend_from_slice(&(unit.len() as u32).to_be_bytes());
                picture.extend_from_slice(unit);
            }
        }
        let picture: Arc<[u8]> = picture.into();
        assert_eq!((format.width,format.height),(1280,640));
        let test = Output::with_hevc_mode(ClinkHevcMode::Off);
        for _ in 0..2 {
            let (peers, _) = test.connect();
            assert_transport_codec(&peers[&ClinkPorts::default().rtp],VideoCodec::H264);
            test.output.on_session(&SessionState { id:1,phase:SessionPhase::Active,reason:None });
            test.output.on_video_format(0,Some(format.clone()));
            for index in 0..10 {
                test.frame(picture.clone(),index*33_333,true);
                thread::sleep(Duration::from_millis(34));
            }
            let stats = test.stats(|s| s.live_frames >= 3);
            assert_eq!((stats.width,stats.height),(1280,640));
            assert!(test.probe.errors.lock().unwrap().is_empty());
            test.close();
        }
    }
